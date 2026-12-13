package gg.aquatic.bot.release

/** The channel the announcements go to. */
interface ReleaseChannel {
    /** Why nothing can be posted right now, empty when the channel is usable. */
    suspend fun problems(): List<String>

    /** Posts the announcement and returns the id of the message. */
    suspend fun post(announcement: ReleaseAnnouncement): Long
}
