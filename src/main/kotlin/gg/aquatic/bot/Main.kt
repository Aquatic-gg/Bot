package gg.aquatic.bot

import gg.aquatic.bot.app.BotApplication
import gg.aquatic.bot.config.ConfigException
import gg.aquatic.bot.config.EnvConfig
import gg.aquatic.bot.logging.Logging
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess

private const val EXIT_BAD_CONFIG = 2

fun main() {
    val config = try {
        EnvConfig.load(System.getenv())
    } catch (invalid: ConfigException) {
        System.err.println(invalid.message)
        exitProcess(EXIT_BAD_CONFIG)
    }

    Logging.apply(config.logLevel)
    val logger = LoggerFactory.getLogger("gg.aquatic.bot.Main")
    config.warnings.forEach { logger.warn("Configuration: {}", it) }
    val code = BotApplication(config).run()
    if (code != 0) exitProcess(code)
}
