package gg.aquatic.bot.ticket

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

internal object TranscriptPartTable : Table("ticket_transcript_parts") {
    val ticketId = long("ticket_id").references(TicketTranscriptTable.ticketId, onDelete = ReferenceOption.CASCADE)
    val position = integer("position")
    val authorKey = varchar("author_key", 64).nullable()
    val content = text("content")

    override val primaryKey = PrimaryKey(ticketId, position)

    init {
        index("ticket_transcript_parts_author", false, authorKey)
    }
}
