package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.testcontainers.postgresql.PostgreSQLContainer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

@Tag("integration")
class MigrationsIT {
    private val postgres = PostgreSQLContainer("postgres:18-alpine")

    @BeforeEach
    fun startPostgres() = postgres.start()

    @AfterEach
    fun stopPostgres() = postgres.stop()

    private fun config() = BotConfig(
        discordToken = "unused",
        guildId = 1L,
        databaseUrl = postgres.jdbcUrl,
        databaseUser = postgres.username,
        databasePassword = postgres.password,
        poolSize = 2,
    )

    @Test
    fun `migrate on an empty database applies every migration and a second run has nothing pending`() {
        val database = ExposedDatabase.connect(postgres.jdbcUrl, user = postgres.username, password = postgres.password)

        val first = Migrations.migrate(database)
        val second = Migrations.migrate(database)

        assertEquals(bundledMigrationCount(), first.applied.size)
        assertTrue(second.applied.isEmpty(), "second run applied ${second.applied}")
    }

    private fun bundledMigrationCount(): Int {
        val directory = checkNotNull(javaClass.classLoader.getResource(Migrations.LOCATION)) { "no ${Migrations.LOCATION} on the classpath" }
        val files = checkNotNull(File(directory.toURI()).list()) { "${Migrations.LOCATION} is not a directory" }
        return files.count { Regex("""V\d+__.+\.sql""").matches(it) }
    }

    @Test
    fun `startup migrates an empty database and the transaction seam answers`() = runBlocking {
        val database = Database(config())

        database.start()
        try {
            assertEquals(true, database.probe.check())
        } finally {
            database.stop()
        }
    }

    @Test
    fun `startup refuses a database migrated by a newer build and names the version`() {
        val connection = ExposedDatabase.connect(postgres.jdbcUrl, user = postgres.username, password = postgres.password)
        val newerBuild = MigrationRegistry.build {
            sql(Migrations.LOCATION)
            sql("db/newer")
        }
        Shift.configure(connection, newerBuild).migrate()

        val failure = assertFailsWith<Exception> { runBlocking { Database(config()).start() } }

        assertTrue("999" in failure.message.orEmpty(), "message did not name the version: ${failure.message}")
    }
}
