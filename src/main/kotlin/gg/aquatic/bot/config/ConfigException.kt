package gg.aquatic.bot.config

/** Every invalid environment variable, each problem names the variable and never its value. */
class ConfigException(val problems: List<String>) :
    RuntimeException("Invalid configuration:\n" + problems.joinToString("\n") { "  - $it" })
