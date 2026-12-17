package gg.aquatic.bot.config

object MarketplaceEnvConfig {
    const val BUILTBYBIT_POLL_MINUTES = "BUILTBYBIT_POLL_MINUTES"
    const val BUILTBYBIT_AUTH_SCHEME = "BUILTBYBIT_AUTH_SCHEME"

    private val POLL_MINUTES = 5..1440

    /** A bad value adds a problem that names the variable and never quotes it. */
    fun load(env: Map<String, String>, problems: MutableList<String>): MarketplaceConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        val minutes = value(BUILTBYBIT_POLL_MINUTES)?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in POLL_MINUTES }.also {
                if (it == null) problems += "$BUILTBYBIT_POLL_MINUTES must be a whole number from ${POLL_MINUTES.first} to ${POLL_MINUTES.last}"
            }
        }
        val scheme = value(BUILTBYBIT_AUTH_SCHEME)?.let { raw ->
            raw.takeIf { MarketplaceConfig.AUTH_SCHEME.matches(it) }.also {
                if (it == null) problems += "$BUILTBYBIT_AUTH_SCHEME must be 1 to 20 letters"
            }
        }
        val id = value("BUILTBYBIT_CLIENT_ID")
        val secret = value("BUILTBYBIT_CLIENT_SECRET")
        val redirect = value("BUILTBYBIT_REDIRECT_URI")
        val oauth = when {
            id == null && secret == null && redirect == null -> null
            id != null && id.matches(Regex("[A-Za-z0-9._~-]{1,128}")) &&
                secret != null && secret.matches(Regex("[!-~]{1,512}")) &&
                redirect != null && BuiltByBitOAuth.validRedirect(redirect) -> BuiltByBitOAuth(id, secret, redirect)
            else -> {
                problems += "Check BUILTBYBIT_CLIENT_ID, BUILTBYBIT_CLIENT_SECRET and BUILTBYBIT_REDIRECT_URI together"
                null
            }
        }
        val voxel = value("VOXEL_API_KEY")?.let { key ->
            key.takeIf { it.matches(Regex("[!-~]{1,512}")) }.also {
                if (it == null) problems += "Check VOXEL_API_KEY"
            }
        }
        return MarketplaceConfig(minutes ?: MarketplaceConfig.DEFAULT_POLL_MINUTES, scheme ?: MarketplaceConfig.DEFAULT_AUTH_SCHEME, oauth, voxel)
    }
}
