package gg.aquatic.bot

import gg.aquatic.bot.app.BotApplication
import gg.aquatic.bot.config.ConfigException
import gg.aquatic.bot.config.EnvConfig
import kotlin.system.exitProcess

private const val EXIT_BAD_CONFIG = 2

fun main() {
    val config = try {
        EnvConfig.load(System.getenv())
    } catch (invalid: ConfigException) {
        System.err.println(invalid.message)
        exitProcess(EXIT_BAD_CONFIG)
    }

    val code = BotApplication(config).run()
    if (code != 0) exitProcess(code)
}
