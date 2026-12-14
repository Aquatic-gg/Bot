package gg.aquatic.bot.config

object VerifyEnvConfig {
    const val VERIFY_REVIEW_CHANNEL_ID = "VERIFY_REVIEW_CHANNEL_ID"

    /**
     * Returns null when the variable is not set (`/verify` stays off). The channel must differ from the ticket, showcase and
     * release channels: it carries other members' purchase proofs, which only staff may see. A problem names the variable and
     * never its value.
     */
    fun load(
        env: Map<String, String>,
        problems: MutableList<String>,
        ticketChannelId: Long?,
        showcaseChannelId: Long?,
        releaseChannelId: Long?,
    ): VerifyConfig? {
        val raw = env[VERIFY_REVIEW_CHANNEL_ID]?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val id = raw.toLongOrNull()?.takeIf { it > 0 }
        if (id == null) {
            problems += "$VERIFY_REVIEW_CHANNEL_ID must be a positive whole number"
            return null
        }
        val clash = when (id) {
            ticketChannelId -> "ticket"
            showcaseChannelId -> "showcase"
            releaseChannelId -> "release"
            else -> return VerifyConfig(id)
        }
        problems += "$VERIFY_REVIEW_CHANNEL_ID must not be the $clash channel"
        return null
    }
}
