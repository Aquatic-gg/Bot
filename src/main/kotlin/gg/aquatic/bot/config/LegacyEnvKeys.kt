package gg.aquatic.bot.config

/** Settings of the removed staff panel. A start on an old `.env` still works; the one warning names the keys, never their values. */
internal object LegacyEnvKeys {
    const val PANEL_ROLE_PERMISSIONS = "PANEL_ROLE_PERMISSIONS"

    private val REMOVED = listOf("PANEL_BASE_URL", "DISCORD_CLIENT_ID", "DISCORD_CLIENT_SECRET", PANEL_ROLE_PERMISSIONS)

    fun warning(env: Map<String, String>): String? {
        fun isSet(name: String) = env[name]?.isNotBlank() == true

        val removed = REMOVED.filter(::isSet)
        val proxy = isSet(ApiEnvConfig.LEGACY_TRUST_PROXY)
        if (removed.isEmpty() && !proxy) return null
        val parts = mutableListOf<String>()
        if (removed.isNotEmpty()) {
            val roleHint = if (PANEL_ROLE_PERMISSIONS in removed) " (${PANEL_ROLE_PERMISSIONS}: use ${StaffEnvConfig.STAFF_ROLE_PERMISSIONS})" else ""
            parts += "${removed.joinToString(", ")} are no longer read and can be removed$roleHint"
        }
        if (proxy) {
            parts += if (isSet(ApiEnvConfig.API_TRUST_PROXY)) {
                "${ApiEnvConfig.LEGACY_TRUST_PROXY} is ignored because ${ApiEnvConfig.API_TRUST_PROXY} is set"
            } else {
                "${ApiEnvConfig.LEGACY_TRUST_PROXY} is the old name of ${ApiEnvConfig.API_TRUST_PROXY}, rename it"
            }
        }
        return parts.joinToString("; ")
    }
}
