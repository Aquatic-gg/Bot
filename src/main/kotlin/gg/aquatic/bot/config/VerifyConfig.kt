package gg.aquatic.bot.config

/** The staff-only channel that receives manual verification reviews and claim conflict flags. */
data class VerifyConfig(
    val reviewChannelId: Long,
    val reminderDays: Int = 3,
    val expiryDays: Int = 14,
)
