package gg.aquatic.bot.config

object ReviewFeedEnvConfig {
    const val REVIEW_FEED_CHANNEL_ID = "REVIEW_FEED_CHANNEL_ID"

    /**
     * Returns null when the variable is not set (the feed stays off). The channel must differ from the ticket, showcase,
     * release and verify review channels: the showcase sweeps its channel and the verify channel holds purchase proofs only
     * staff may see. A problem names the variable and never its value.
     */
    fun load(
        env: Map<String, String>,
        problems: MutableList<String>,
        ticketChannelId: Long?,
        showcaseChannelId: Long?,
        releaseChannelId: Long?,
        verifyChannelId: Long?,
    ): ReviewFeedConfig? {
        val raw = env[REVIEW_FEED_CHANNEL_ID]?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val id = raw.toLongOrNull()?.takeIf { it > 0 }
        if (id == null) {
            problems += "$REVIEW_FEED_CHANNEL_ID must be a positive whole number"
            return null
        }
        val clash = when (id) {
            ticketChannelId -> "ticket"
            showcaseChannelId -> "showcase"
            releaseChannelId -> "release"
            verifyChannelId -> "verify review"
            else -> return ReviewFeedConfig(id)
        }
        problems += "$REVIEW_FEED_CHANNEL_ID must not be the $clash channel"
        return null
    }
}
