package gg.aquatic.bot.ticket

/** A direct message with an optional file and, when [ratingTicketId] is set, the five rating buttons of that ticket. */
class DmMessage(
    val text: String,
    val fileName: String? = null,
    val fileBytes: ByteArray? = null,
    val ratingTicketId: Long? = null,
) {
    init {
        require((fileName == null) == (fileBytes == null)) { "A file needs both its name and its bytes" }
    }
}
