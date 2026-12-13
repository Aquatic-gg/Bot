package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import kotlinx.coroutines.runBlocking
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

/**
 * One Postgres container per JVM, a fresh database per call. The audit table refuses TRUNCATE, so tests isolate by
 * database instead of by cleaning, and a container per test would run out of ports.
 */
internal object PostgresTestDatabase {
    private val counter = AtomicInteger()

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer("postgres:18-alpine").also { it.start() }
    }

    fun fresh(migrate: Boolean = true): ExposedDatabase {
        val config = freshConfig()
        val database = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        if (migrate) Migrations.migrate(database)
        return database
    }

    /** An empty database, not migrated; start a [Database] on it to get the service under test. */
    fun freshConfig(): BotConfig {
        val name = "it_${counter.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        return BotConfig(
            discordToken = "unused",
            guildId = 1L,
            databaseUrl = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/$name",
            databaseUser = container.username,
            databasePassword = container.password,
            poolSize = 3,
        )
    }

    const val OWNER_ROLE = "bot_owner_it"
    const val APP_ROLE = "bot_app_it"

    // Roles are cluster-wide, so they are created once per JVM; the passwords never leave the test JVM.
    val ownerPassword: String = UUID.randomUUID().toString()
    val appPassword: String = UUID.randomUUID().toString()

    private val rolesCreated: Boolean by lazy {
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use {
                it.execute("CREATE ROLE $OWNER_ROLE LOGIN NOSUPERUSER PASSWORD '$ownerPassword'")
                it.execute("CREATE ROLE $APP_ROLE LOGIN NOSUPERUSER PASSWORD '$appPassword'")
            }
        }
        true
    }

    /** An empty database owned by [OWNER_ROLE], configured to migrate as it and serve as [APP_ROLE]. */
    fun freshTwoRoleConfig(databaseOwner: String = OWNER_ROLE): BotConfig {
        check(rolesCreated)
        val name = "it_${counter.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name OWNER $databaseOwner") }
        }
        return BotConfig(
            discordToken = "unused",
            guildId = 1L,
            databaseUrl = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/$name",
            databaseUser = APP_ROLE,
            databasePassword = appPassword,
            migrationUser = OWNER_ROLE,
            migrationPassword = ownerPassword,
            poolSize = 3,
        )
    }

    private val started = ConcurrentLinkedQueue<Database>()

    /** A started [Database] service on a fresh migrated database; its pool is closed when the test ends. */
    fun startedService(config: BotConfig = freshConfig()): Database {
        val database = Database(config)
        started.add(database)
        runBlocking { database.start() }
        return database
    }

    fun closeStarted() {
        while (true) {
            val database = started.poll() ?: return
            runBlocking { database.stop() }
        }
    }
}
