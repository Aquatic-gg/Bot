package gg.aquatic.bot.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import gg.aquatic.bot.config.LogLevel
import org.slf4j.LoggerFactory

object Logging {
    fun apply(level: LogLevel) {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        root.level = Level.valueOf(level.name)
    }
}
