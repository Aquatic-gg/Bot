package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import org.postgresql.Driver
import java.net.InetAddress
import java.net.ServerSocket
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
            val pool = Database(config("jdbc:postgresql://127.0.0.1:${silent.localPort}/bot", 1)).hikariConfig()
            val properties = Properties().apply {
                putAll(pool.dataSourceProperties)
                setProperty("user", pool.username)
                setProperty("password", pool.password)
            }

            val elapsed = measureTime {
                assertFailsWith<java.sql.SQLException> { Driver().connect(pool.jdbcUrl, properties) }
            }

            assertTrue(elapsed < 10.seconds, "connect blocked for $elapsed")
        }
    }
}
