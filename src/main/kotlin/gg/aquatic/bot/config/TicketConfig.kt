package gg.aquatic.bot.config

data class TicketConfig(
    val channelId: Long,
    val supportRoleId: Long,
    val maxOpen: Int = DEFAULT_MAX_OPEN,
    val inactivityWarnHours: Int = DEFAULT_WARN_HOURS,
    val inactivityCloseHours: Int = DEFAULT_CLOSE_HOURS,
    val transcriptRetentionDays: Int? = null,
) {
    companion object {
        const val DEFAULT_MAX_OPEN = 2
        const val DEFAULT_WARN_HOURS = 48
        const val DEFAULT_CLOSE_HOURS = 24
    }
}
