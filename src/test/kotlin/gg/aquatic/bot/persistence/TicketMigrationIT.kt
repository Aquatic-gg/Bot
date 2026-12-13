package gg.aquatic.bot.persistence

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

@Tag("integration")
class TicketMigrationIT {
    private val before = listOf(
        "V1__baseline.sql",
        "V2__audit_log.sql",
        "V3__products.sql",
        "V4__licenses.sql",
        "V5__retired_product_roles.sql",
    )

    /** A registry that holds only the files up to V5, read from the same classpath files the real one uses. */
    private fun registryUpToV5(directory: Path): MigrationRegistry {
        val location = directory.resolve(Migrations.LOCATION)
        Files.createDirectories(location)
        for (name in before) {
            val source = checkNotNull(javaClass.classLoader.getResourceAsStream("${Migrations.LOCATION}/$name")) { name }
            source.use { Files.copy(it, location.resolve(name)) }
        }
        val loader = URLClassLoader(arrayOf(directory.toUri().toURL()), null)
        return MigrationRegistry.build { sql(Migrations.LOCATION, classLoader = loader) }
    }

    private fun count(connection: Connection, table: String): Int =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT count(*) FROM $table").use { it.next(); it.getInt(1) }
        }

    @Test
    fun `a database migrated to V5 keeps its rows through every later migration and then accepts tickets`() {
        val config = PostgresTestDatabase.freshConfig()
        val database = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        val directory = Files.createTempDirectory("ticket-migration")
        try {
            val old = Shift.configure(database, registryUpToV5(directory)).migrate()
            assertEquals(5, old.applied.size)

            DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use { connection ->
                connection.createStatement().use {
                    it.execute("INSERT INTO subjects (discord_user_id) VALUES (42)")
                    it.execute("INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')")
                    it.execute(
                        "INSERT INTO licenses (product_id, holder_discord_id, source, status) " +
                            "SELECT id, 42, 'MANUAL', 'ACTIVE' FROM products",
                    )
                    it.execute("INSERT INTO retired_product_roles (role_id) VALUES (7)")
                    it.execute(
                        "INSERT INTO audit_log (actor_kind, actor_source, action, target_kind, target_id, reason) " +
                            "VALUES ('SYSTEM', 'test', 'product.create', 'PRODUCT', 1, 'seed row')",
                    )
                }

                val upgraded = Migrations.migrate(database)

                assertEquals(BundledMigrations.count() - before.size, upgraded.applied.size)
                assertEquals(1, count(connection, "subjects"))
                assertEquals(1, count(connection, "products"))
                assertEquals(1, count(connection, "licenses"))
                assertEquals(1, count(connection, "retired_product_roles"))
                assertEquals(1, count(connection, "audit_log"))
                connection.createStatement().use {
                    it.execute(
                        "INSERT INTO tickets (opener_subject, product_id, status, priority, mc_version, server_software, plugin_version) " +
                            "SELECT s.id, p.id, 'OPEN', 'BUYER', '1.21', 'Paper', '1.0' FROM subjects s, products p",
                    )
                }
                assertEquals(1, count(connection, "tickets"))
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the schema refuses a ticket with an unknown status or a rating out of range`() {
        val config = PostgresTestDatabase.freshConfig()
        val database = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        Migrations.migrate(database)

        DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use { connection ->
            connection.createStatement().use {
                it.execute("INSERT INTO subjects (discord_user_id) VALUES (1)")
                it.execute("INSERT INTO products (slug, name, status) VALUES ('p', 'P', 'ACTIVE')")
            }
            fun insert(status: String, rating: String) = connection.createStatement().use {
                it.execute(
                    "INSERT INTO tickets (opener_subject, product_id, status, priority, mc_version, server_software, plugin_version, rating) " +
                        "SELECT s.id, p.id, '$status', 'NORMAL', '1', 'x', '1', $rating FROM subjects s, products p",
                )
            }

            assertFailsWith<SQLException> { insert("BOGUS", "NULL") }
            assertFailsWith<SQLException> { insert("CLOSED", "6") }
            assertFailsWith<SQLException> { insert("CLOSED", "0") }
            insert("CLOSED", "5")
        }
    }
}
