package gg.aquatic.bot.persistence

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.AuditRetentionJob
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase
import org.jetbrains.exposed.v1.jdbc.transactions.transaction as exposedTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Tag
import org.slf4j.LoggerFactory
import java.util.UUID
import java.sql.DriverManager
import java.sql.SQLException
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class DatabaseRolesIT {
    private val insufficientPrivilege = "42501"

    private fun <T> asApp(config: BotConfig, block: (java.sql.Connection) -> T): T =
        DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use(block)

    private fun <T> asOwner(config: BotConfig, block: (java.sql.Connection) -> T): T =
        DriverManager.getConnection(config.databaseUrl, config.migrationUser, config.migrationPassword).use(block)

    private fun java.sql.Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

    private fun java.sql.Connection.scalar(sql: String): String? =
        createStatement().use { statement -> statement.executeQuery(sql).use { if (it.next()) it.getString(1) else null } }

    private fun assertDenied(connection: java.sql.Connection, sql: String) {
        val failure = assertFailsWith<SQLException>(sql) { connection.execute(sql) }
        assertEquals(insufficientPrivilege, failure.sqlState, sql)
    }

    private fun seedAudit(service: Database, ageDays: Long, text: String) = runBlocking {
        service.transaction {
            AuditTable.insert {
                it[occurredAt] = OffsetDateTime.now().minusDays(ageDays)
                it[actorKind] = "SYSTEM"
                it[actorSource] = "test"
                it[action] = "product.create"
                it[targetKind] = "PRODUCT"
                it[targetId] = 1L
                it[reason] = text
            }
        }
    }

    private fun reasons(service: Database): List<String> =
        runBlocking { service.transaction { AuditTable.selectAll().map { it[AuditTable.reason] } } }

    @Test
    fun `the app role cannot disable, drop or replace the audit triggers`() {
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        PostgresTestDatabase.startedService(config)

        asApp(config) { connection ->
            assertDenied(connection, "ALTER TABLE audit_log DISABLE TRIGGER ALL")
            assertDenied(connection, "DROP TRIGGER audit_log_no_change ON audit_log")
            assertDenied(connection, "DROP TABLE audit_log")
            assertDenied(
                connection,
                "CREATE OR REPLACE FUNCTION audit_log_guard() RETURNS trigger LANGUAGE plpgsql AS \$\$ BEGIN RETURN NULL; END; \$\$",
            )
            assertDenied(connection, "ALTER TABLE audit_log OWNER TO ${PostgresTestDatabase.APP_ROLE}")
        }

        asOwner(config) { connection ->
            val states = connection.scalar(
                "SELECT string_agg(DISTINCT tgenabled::text, ',') FROM pg_trigger " +
                    "WHERE tgrelid = 'audit_log'::regclass AND NOT tgisinternal",
            )
            assertEquals("O", states)
        }
    }

    @Test
    fun `the app role cannot delete audit rows even with the purge flag`() {
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        val service = PostgresTestDatabase.startedService(config)
        seedAudit(service, 40, "forty days old")

        asApp(config) { connection ->
            connection.execute("SELECT set_config('bot.audit_purge', 'on', false)")
            assertDenied(connection, "DELETE FROM audit_log")
            assertDenied(connection, "UPDATE audit_log SET reason = 'rewritten history'")
            assertDenied(connection, "TRUNCATE audit_log")
        }

        assertEquals(listOf("forty days old"), reasons(service))
    }

    @Test
    fun `retention still purges as the app role`() {
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        val service = PostgresTestDatabase.startedService(config)
        seedAudit(service, 40, "forty days old")
        seedAudit(service, 10, "ten days old")

        runBlocking { AuditRetentionJob(service, 30).run() }

        assertEquals(listOf("ten days old"), reasons(service))
    }

    @Test
    fun `migrations run as the owner and the bot serves as the app role`() {
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        val service = PostgresTestDatabase.startedService(config)

        asOwner(config) { connection ->
            val owners = connection.scalar("SELECT string_agg(DISTINCT tableowner, ',') FROM pg_tables WHERE schemaname = current_schema()")
            assertEquals(PostgresTestDatabase.OWNER_ROLE, owners)
        }
        val current = runBlocking { service.transaction { exec("SELECT current_user") { it.next(); it.getString(1) } } }
        assertEquals(PostgresTestDatabase.APP_ROLE, current)

        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("because tests"))
        val input = assertIs<Validation.Valid<ProductInput>>(
            ProductRules.input("crates", "Crates", null, 7L, "https://example.com/v", "1.21"),
        ).value
        val created = runBlocking { ProductService(AuditedTransactions(service)).create(staff, reason, input) }
        assertIs<ProductResult.Ok<Product>>(created)

        asApp(config) { connection ->
            assertDenied(connection, "DELETE FROM schema_history")
            assertDenied(connection, "CREATE TABLE app_made (id integer)")
        }
    }

    @Test
    fun `a table added after the first start is granted at the next start`() {
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        runBlocking { PostgresTestDatabase.startedService(config).stop() }
        asOwner(config) { it.execute("CREATE TABLE later_it (id BIGSERIAL PRIMARY KEY, note text)") }
        asApp(config) { assertDenied(it, "INSERT INTO later_it (note) VALUES ('early')") }

        PostgresTestDatabase.startedService(config)

        asApp(config) { connection ->
            connection.execute("INSERT INTO later_it (note) VALUES ('after restart')")
            assertEquals("after restart", connection.scalar("SELECT note FROM later_it"))
        }
    }

    @Test
    fun `start is refused when the app role is a superuser`() {
        val superuser = PostgresTestDatabase.freshConfig()
        val config = PostgresTestDatabase.freshTwoRoleConfig()
            .copy(databaseUser = superuser.databaseUser, databasePassword = superuser.databasePassword)

        assertRefused(config, superuser)
    }

    @Test
    fun `start is refused when the app role owns the tables`() {
        val superuser = PostgresTestDatabase.freshConfig()
        val owned = PostgresTestDatabase.freshTwoRoleConfig(PostgresTestDatabase.APP_ROLE)
        val config = owned.copy(migrationUser = owned.databaseUser, migrationPassword = owned.databasePassword)

        assertRefused(config, superuser, "must not own tables")
    }

    @Test
    fun `start is refused when the app role owns the schema although it owns no table`() {
        val superuser = PostgresTestDatabase.freshConfig()
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        asSuperuser(config, superuser) {
            it.execute("ALTER SCHEMA public OWNER TO ${PostgresTestDatabase.APP_ROLE}")
            it.execute("GRANT CREATE ON SCHEMA public TO ${PostgresTestDatabase.OWNER_ROLE}")
        }

        assertRefused(config, superuser, "must not own the schema")
    }

    @Test
    fun `start is refused when the app role owns the database although the schema is not its own`() {
        val superuser = PostgresTestDatabase.freshConfig()
        val config = PostgresTestDatabase.freshTwoRoleConfig(PostgresTestDatabase.APP_ROLE)
        asSuperuser(config, superuser) { it.execute("ALTER SCHEMA public OWNER TO ${PostgresTestDatabase.OWNER_ROLE}") }

        assertRefused(config, superuser, "must not own the database")
    }

    @Test
    fun `start is refused when the app role is a member of the owner role`() {
        val superuser = PostgresTestDatabase.freshConfig()
        val config = PostgresTestDatabase.freshTwoRoleConfig()
        val member = "member_it_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val password = UUID.randomUUID().toString()
        asSuperuser(config, superuser) {
            it.execute("CREATE ROLE $member LOGIN NOSUPERUSER PASSWORD '$password' IN ROLE ${PostgresTestDatabase.OWNER_ROLE}")
        }

        assertRefused(config.copy(databaseUser = member, databasePassword = password), superuser, "must not be a member of the role behind")
    }

    @Test
    fun `verify refuses an app role that cannot append to the audit log`() {
        val superuser = PostgresTestDatabase.freshConfig()
        PostgresTestDatabase.startedService(superuser)
        val bare = "bare_it_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val password = UUID.randomUUID().toString()
        asSuperuser(superuser, superuser) { it.execute("CREATE ROLE $bare LOGIN NOSUPERUSER PASSWORD '$password'") }

        val exposed = ExposedDatabase.connect(getNewConnection = { DriverManager.getConnection(superuser.databaseUrl, bare, password) })
        try {
            val failure = assertFailsWith<IllegalStateException> { exposedTransaction(exposed) { RoleGrants.verify(this) } }
            assertContains(failure.message.orEmpty(), "DATABASE_USER")
            assertContains(failure.message.orEmpty(), "cannot write audit_log")
        } finally {
            TransactionManager.closeAndUnregister(exposed)
        }
    }

    @Test
    fun `single-role mode logs one warning that names the migration variable`() {
        val logger = LoggerFactory.getLogger(Database::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        try {
            PostgresTestDatabase.startedService(PostgresTestDatabase.freshConfig())
        } finally {
            logger.detachAppender(appender)
        }

        val warnings = appender.list.filter { it.level == Level.WARN }
        assertEquals(1, warnings.size, warnings.toString())
        assertContains(warnings.single().formattedMessage, "DATABASE_MIGRATION_USER")
    }

    private fun asSuperuser(config: BotConfig, superuser: BotConfig, block: (java.sql.Connection) -> Unit) {
        DriverManager.getConnection(config.databaseUrl, superuser.databaseUser, superuser.databasePassword).use(block)
    }

    private fun assertRefused(config: BotConfig, superuser: BotConfig, reason: String? = null) {
        val service = Database(config)
        val failure = assertFailsWith<IllegalStateException> { runBlocking { service.start() } }

        val message = failure.message.orEmpty()
        assertTrue("DATABASE_USER" in message, message)
        if (reason != null) assertContains(message, reason)
        for (secret in listOfNotNull(config.databasePassword, config.migrationPassword)) assertFalse(secret in message, "the message leaks a password")
        assertFailsWith<IllegalStateException> { runBlocking { service.transaction { exec("SELECT 1") } } }
        assertEquals("0", openConnections(config, superuser))
    }

    private fun openConnections(config: BotConfig, superuser: BotConfig): String? {
        val name = config.databaseUrl.substringAfterLast('/')
        DriverManager.getConnection(config.databaseUrl, superuser.databaseUser, superuser.databasePassword).use { connection ->
            val deadline = System.nanoTime() + 5_000_000_000L
            var count = connection.scalar("SELECT count(*) FROM pg_stat_activity WHERE datname = '$name' AND pid <> pg_backend_pid()")
            while (count != "0" && System.nanoTime() < deadline) {
                Thread.sleep(50)
                count = connection.scalar("SELECT count(*) FROM pg_stat_activity WHERE datname = '$name' AND pid <> pg_backend_pid()")
            }
            return count
        }
    }
}
