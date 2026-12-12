package gg.aquatic.bot.config

enum class LogLevel {
    TRACE, DEBUG, INFO, WARN, ERROR;

    companion object {
        val DEFAULT = INFO

        fun parse(raw: String): LogLevel? = entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}
