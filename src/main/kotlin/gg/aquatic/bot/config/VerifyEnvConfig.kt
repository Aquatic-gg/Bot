package gg.aquatic.bot.config

object VerifyEnvConfig {
    const val VERIFY_REVIEW_CHANNEL_ID = "VERIFY_REVIEW_CHANNEL_ID"
    private const val REMINDER = "VERIFY_REVIEW_REMINDER_DAYS"
    private const val EXPIRY = "VERIFY_REVIEW_EXPIRY_DAYS"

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
            else -> null
        }
        if (clash != null) {
            problems += "$VERIFY_REVIEW_CHANNEL_ID must not be the $clash channel"
            return null
        }
        fun days(key: String, default: Int): Int? {
            val text = env[key]?.trim()?.takeIf { it.isNotEmpty() } ?: return default
            val value = text.toIntOrNull()?.takeIf { it in 1..365 }
            if (value == null) problems += "$key must be a whole number from 1 to 365"
            return value
        }
        val defaults = VerifyConfig(id)
        val reminder = days(REMINDER, defaults.reminderDays)
        val expiry = days(EXPIRY, defaults.expiryDays)
        if (reminder == null || expiry == null) return null
        if (reminder >= expiry) {
            problems += "$REMINDER must be less than $EXPIRY"
            return null
        }
        return VerifyConfig(id, reminder, expiry)
    }
}
