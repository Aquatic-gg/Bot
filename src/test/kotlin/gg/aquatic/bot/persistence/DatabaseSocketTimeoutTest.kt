package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.postgresql.Driver
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class DatabaseSocketTimeoutTest {
    private fun config(url: String, timeoutSeconds: Int) = BotConfig(
        discordToken = "unused",
        guildId = 1L,
        databaseUrl = url,
        databaseUser = "bot",
        databasePassword = "unused",
        databaseSocketTimeoutSeconds = timeoutSeconds,
    )

    @Test
    fun `the pool config hands the configured socket timeout to the driver`() {
        val pool = Database(config("jdbc:postgresql://db:5432/bot", 17)).hikariConfig()

        assertEquals("17", pool.dataSourceProperties.getProperty("socketTimeout"))
    }

    @Test
    fun `a server that accepts and never answers fails the connection at the timeout instead of blocking`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
            // sslmode=disable: the default SSL probe has its own 5 s limit and would end the wait before socketTimeout does.
            val url = "jdbc:postgresql://127.0.0.1:${silent.localPort}/bot?sslmode=disable"
            val pool = Database(config(url, 1)).hikariConfig()
            val properties = Properties().apply {
                putAll(pool.dataSourceProperties)
                setProperty("user", pool.username)
                setProperty("password", pool.password)
            }

            lateinit var failure: java.sql.SQLException
            val elapsed = measureTime {
                // Preemptive, so a missing timeout fails the test instead of hanging the build.
                assertTimeoutPreemptively(Duration.ofSeconds(15)) {
                    failure = assertFailsWith<java.sql.SQLException> { Driver().connect(pool.jdbcUrl, properties) }
                }
            }

            assertTrue(failure.cause is SocketTimeoutException, "failed for another reason: $failure")
            assertTrue(elapsed < 4.seconds, "connect blocked for $elapsed")
        }
    }
}
