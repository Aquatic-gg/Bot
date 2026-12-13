package gg.aquatic.bot.release

/** What goes into the channel: an embed, a link button to the release page and, when set, the one role it pings. */
data class ReleaseAnnouncement(
    val title: String,
    val description: String,
    val url: String?,
    val pingRoleId: Long?,
)
