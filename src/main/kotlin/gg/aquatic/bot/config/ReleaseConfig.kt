package gg.aquatic.bot.config

/** Where release announcements go and the secret GitHub signs its webhook with; [webhookSecret] is never printed. */
data class ReleaseConfig(val channelId: Long, val webhookSecret: String) {
    override fun toString(): String = "ReleaseConfig(channelId=$channelId, webhookSecret=<redacted>)"
}
