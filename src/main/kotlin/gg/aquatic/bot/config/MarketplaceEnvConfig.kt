package gg.aquatic.bot.config

object MarketplaceEnvConfig {
    const val BUILTBYBIT_POLL_MINUTES = "BUILTBYBIT_POLL_MINUTES"
    const val BUILTBYBIT_AUTH_SCHEME = "BUILTBYBIT_AUTH_SCHEME"

    private val POLL_MINUTES = 5..1440
    private val SCHEME = Regex("[A-Za-z]{1,20}")

    /** Both variables are optional; a bad value adds a problem that names the variable and never quotes it. */
    fun load(env: Map<String, String>, problems: MutableList<String>): MarketplaceConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        val minutes = value(BUILTBYBIT_POLL_MINUTES)?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in POLL_MINUTES }.also {
                if (it == null) problems += "$BUILTBYBIT_POLL_MINUTES must be a whole number from ${POLL_MINUTES.first} to ${POLL_MINUTES.last}"
            }
        }
        val scheme = value(BUILTBYBIT_AUTH_SCHEME)?.let { raw ->
            raw.takeIf { SCHEME.matches(it) }.also {
                if (it == null) problems += "$BUILTBYBIT_AUTH_SCHEME must be 1 to 20 letters"
            }
        }
        return MarketplaceConfig(minutes ?: MarketplaceConfig.DEFAULT_POLL_MINUTES, scheme ?: MarketplaceConfig.DEFAULT_AUTH_SCHEME)
    }
}
