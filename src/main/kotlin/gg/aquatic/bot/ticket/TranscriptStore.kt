package gg.aquatic.bot.ticket

import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset

/** Stored transcripts, keyed by the opener's subject, and the state a closed ticket is in towards delivering one. */
class TranscriptStore(private val database: Database) {
    /** Keeps the first text stored for the ticket, so a retried finish reuses what the thread looked like at close. */
    suspend fun save(ticket: Ticket, text: String, truncated: Boolean) {
        database.transaction {
            TicketTranscriptTable.insertIgnore {
                it[ticketId] = ticket.id
                it[subjectId] = ticket.openerSubject
                it[body] = text
                it[TicketTranscriptTable.truncated] = truncated
            }
        }
    }

    suspend fun body(ticketId: Long): String? = database.transaction {
        TicketTranscriptTable.selectAll().where { TicketTranscriptTable.ticketId eq ticketId }.singleOrNull()?.get(TicketTranscriptTable.body)
    }

    suspend fun state(ticketId: Long): TranscriptState? = database.transaction {
        TicketTable.selectAll().where { TicketTable.id eq ticketId }.singleOrNull()?.get(TicketTable.transcriptState)?.let(TranscriptState::valueOf)
    }

    /** Deletes the stored transcripts created before [before]; the tickets keep their state, only the text is gone. */
    suspend fun purgeBefore(before: Instant): Int = database.transaction {
        val horizon = before.atOffset(ZoneOffset.UTC)
        TicketTranscriptTable.deleteWhere { createdAt less horizon }
    }

    /** Moves a PENDING transcript to [state]; false when it was not PENDING, so a finish that lost a race records nothing twice. */
    suspend fun settle(ticketId: Long, state: TranscriptState): Boolean = database.transaction {
        TicketTable.update({ (TicketTable.id eq ticketId) and (TicketTable.transcriptState eq TranscriptState.PENDING.name) }) {
            it[transcriptState] = state.name
        } > 0
    }
}
