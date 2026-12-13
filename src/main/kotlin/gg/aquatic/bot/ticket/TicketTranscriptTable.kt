package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.SubjectTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object TicketTranscriptTable : Table("ticket_transcripts") {
    val ticketId = long("ticket_id").references(TicketTable.id)
    val subjectId = long("subject_id").references(SubjectTable.id)
    val body = text("body")
    val truncated = bool("truncated")
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(ticketId)

    init {
        index("ticket_transcripts_subject", false, subjectId)
    }
}
