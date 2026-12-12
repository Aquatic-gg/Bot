package gg.aquatic.bot.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import gg.aquatic.bot.config.LogLevel
import org.slf4j.LoggerFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LoggingTest {
    private val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
    private val before = root.level

    @AfterTest
    fun restore() {
        root.level = before
    }

    @Test
    fun `apply sets the root logger to every configured level`() {
        for (level in LogLevel.entries) {
            Logging.apply(level)

            assertEquals(Level.valueOf(level.name), root.level, level.name)
        }
    }

    @Test
    fun `the packaged logback configuration starts at INFO, never DEBUG`() {
        assertEquals(Level.INFO, before)
    }
}
