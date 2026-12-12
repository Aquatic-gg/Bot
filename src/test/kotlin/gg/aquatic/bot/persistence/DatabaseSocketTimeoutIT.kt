package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Tag("integration")
class DatabaseSocketTimeoutIT {
    private val postgres = PostgreSQLContainer("postgres:18-alpine")

    @BeforeEach
    fun startPostgres() = postgres.start()

    @AfterEach
    fun stopPostgres() = postgres.stop()

    private fun config(timeoutSeconds: Int) = BotConfig(
        discordToken = "unused",
        guildId = 1L,
        databaseUrl = postgres.jdbcUrl,
        databaseUser = postgres.username,
        databasePassword = postgres.password,
        poolSize = 2,
        databaseSocketTimeoutSeconds = timeoutSeconds,
    )

    @Test
    fun `a stalled query fails at the socket timeout and the pool serves the next query`() = runBlocking {
        val database = Database(config(timeoutSeconds = 1))
        database.start()
        try {
            val elapsed = measureTime {
                assertFailsWith<Exception> { database.transaction { exec("SELECT pg_sleep(30)") } }
            }

            assertTrue(elapsed < 15.seconds, "the stalled query blocked for $elapsed")
            assertEquals(true, database.probe.check())
        } finally {
            database.stop()
        }
    }
}
