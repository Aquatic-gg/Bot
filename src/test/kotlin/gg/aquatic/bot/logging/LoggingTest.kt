package gg.aquatic.bot.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.ConsoleAppender
import gg.aquatic.bot.config.LogLevel
import org.slf4j.LoggerFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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

    @Test
    fun `the console removes Discord ids from both a message and the exception text`() {
        val console = root.getAppender("CONSOLE") as ConsoleAppender<ILoggingEvent>
        val event = LoggingEvent(
            javaClass.name, root, Level.WARN, "Request 42 failed for 123456789012345678",
            IllegalStateException("unknown member 999999999999999999"), null,
        )
        val text = console.encoder.encode(event).decodeToString()
        assertContains(text, "Request 42 failed")
        assertContains(text, "unknown member")
        assertFalse("123456789012345678" in text)
        assertFalse("999999999999999999" in text)
    }
}
