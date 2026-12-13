package gg.aquatic.bot.config

object ShowcaseEnvConfig {
    const val SHOWCASE_CHANNEL_ID = "SHOWCASE_CHANNEL_ID"

    /**
     * Returns null when the variable is not set (the showcase stays off). The channel must not be the ticket channel:
     * the showcase keeps the messages of that channel in line with the registry.
     */
    fun load(env: Map<String, String>, problems: MutableList<String>, ticketChannelId: Long?): ShowcaseConfig? {
        val raw = env[SHOWCASE_CHANNEL_ID]?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val id = raw.toLongOrNull()?.takeIf { it > 0 }
        if (id == null) {
            problems += "$SHOWCASE_CHANNEL_ID must be a positive whole number"
            return null
        }
        if (id == ticketChannelId) {
            problems += "$SHOWCASE_CHANNEL_ID must not be the ticket channel"
            return null
        }
        return ShowcaseConfig(id)
    }
}
