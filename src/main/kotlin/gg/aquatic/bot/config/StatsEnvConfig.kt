package gg.aquatic.bot.config

object StatsEnvConfig {
    const val STATS_REFRESH_MINUTES = "STATS_REFRESH_MINUTES"
    const val BUILTBYBIT_API_TOKEN = "BUILTBYBIT_API_TOKEN"
    const val GITHUB_API_TOKEN = "GITHUB_API_TOKEN"

    private const val MAX_TOKEN_LENGTH = 256
    private val REFRESH_MINUTES = 30..1440

    // A token goes into a header: printable characters only, so it can never smuggle a second header line.
    private val TOKEN = Regex("[\\x21-\\x7E]{1,$MAX_TOKEN_LENGTH}")

    /** Every variable is optional; a bad value adds a problem that names the variable and never quotes it. */
    fun load(env: Map<String, String>, problems: MutableList<String>): StatsConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        fun token(name: String): String? {
            val raw = value(name) ?: return null
            if (!TOKEN.matches(raw)) {
                problems += "$name must be one token of printable characters without spaces, at most $MAX_TOKEN_LENGTH long"
                return null
            }
            return raw
        }

        val minutes = value(STATS_REFRESH_MINUTES)?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in REFRESH_MINUTES }.also {
                if (it == null) problems += "$STATS_REFRESH_MINUTES must be a whole number from ${REFRESH_MINUTES.first} to ${REFRESH_MINUTES.last}"
            }
        }
        return StatsConfig(minutes ?: StatsConfig.DEFAULT_REFRESH_MINUTES, token(BUILTBYBIT_API_TOKEN), token(GITHUB_API_TOKEN))
    }
}
