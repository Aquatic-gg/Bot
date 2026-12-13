package gg.aquatic.bot.release

/** The channel the announcements go to. */
interface ReleaseChannel {
    /** False while the guild is not connected or the channel is not visible: an outage, not a fault of the setup. */
    suspend fun available(): Boolean

    /** Why nothing can be posted right now, empty when the channel is usable. */
    suspend fun problems(): List<String>

    /** Posts the announcement and returns the id of the message. */
    suspend fun post(announcement: ReleaseAnnouncement): Long
}
