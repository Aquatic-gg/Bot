package gg.aquatic.bot.ticket

import java.time.Instant

/** One message of a ticket thread, as plain text; [attachmentUrls] are links, never the files. */
data class TranscriptLine(
    val at: Instant,
    val author: String,
    val content: String,
    val attachmentUrls: List<String> = emptyList(),
    val authorId: Long? = null,
)
