package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.privacy.ErasureCutoffTable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections

/** Stored transcripts, keyed by the opener's subject, and the state a closed ticket is in towards delivering one. */
class TranscriptStore(private val database: Database) {
    private val retention = Mutex()
    private val delivering = Collections.synchronizedSet(mutableSetOf<Long>())

    // Both delivery paths reserve before reading. Only admission waits for a purge.
    // No lock or transaction spans a Discord call.
    internal suspend fun reserve(ticketId: Long): AutoCloseable? = retention.withLock {
        if (!delivering.add(ticketId)) return@withLock null
        AutoCloseable { delivering.remove(ticketId) }
    }

    /** Checked under the erasure transaction's exclusive table locks, before removing any authors. */
    internal fun sendingFor(tx: JdbcTransaction, userId: Long): Boolean = tx.run {
        val busy = synchronized(delivering) { delivering.toList() }
        if (busy.isEmpty()) return@run false
        val opener = SubjectTable.select(SubjectTable.id).where { SubjectTable.discordUserId eq userId }
        TicketTranscriptTable.select(TicketTranscriptTable.ticketId).where {
            (TicketTranscriptTable.ticketId inList busy) and (TicketTranscriptTable.subjectId inSubQuery opener)
        }.limit(1).any() || TranscriptPartTable.select(TranscriptPartTable.ticketId).where {
            (TranscriptPartTable.ticketId inList busy) and (TranscriptPartTable.authorKey eq ErasureCutoffTable.authorKey(userId))
        }.limit(1).any()
    }

    /** Keeps the first text stored for the ticket, so a retried finish reuses what the thread looked like at close. */
    internal suspend fun save(ticket: Ticket, history: ThreadHistory): String? = database.transaction {
        val row = TicketTable.selectAll().where { TicketTable.id eq ticket.id }.forUpdate().singleOrNull()
        if (row?.get(TicketTable.transcriptState) != TranscriptState.PENDING.name) return@transaction null
        read(ticket.id)?.let { return@transaction it }

        // A ticket opened before another participant's erasure can still contain their old messages on Discord.
        val erased = ErasureCutoffTable.erasedThrough(this, history.lines.mapNotNull { it.authorId }.toSet())
        val lines = history.lines.filterNot { line ->
            val cutoff = line.authorId?.let(erased::get)
            cutoff != null && line.at <= cutoff
        }
        val parts = mutableListOf<Pair<String?, String>>()
        val rendered = TranscriptRender.render(history.copy(lines = lines)) { author, text ->
            parts.add(author?.let(ErasureCutoffTable::authorKey) to text)
        }
        TicketTranscriptTable.insert {
            it[ticketId] = ticket.id
            it[subjectId] = ticket.openerSubject
            it[body] = ""
            it[truncated] = rendered.truncated
        }
        TranscriptPartTable.batchInsert(parts.withIndex(), shouldReturnGeneratedValues = false) { (index, part) ->
            this[TranscriptPartTable.ticketId] = ticket.id
            this[TranscriptPartTable.position] = index
            this[TranscriptPartTable.authorKey] = part.first
            this[TranscriptPartTable.content] = part.second
        }
        rendered.text
    }

    suspend fun body(ticketId: Long): String? = database.transaction {
        // A send admitted after the eraser checked reservations must read the post-erasure body.
        exec("LOCK TABLE ticket_transcripts IN ROW SHARE MODE")
        read(ticketId)
    }

    private fun JdbcTransaction.read(ticketId: Long): String? {
        val legacy = TicketTranscriptTable.selectAll().where { TicketTranscriptTable.ticketId eq ticketId }
            .singleOrNull()?.get(TicketTranscriptTable.body) ?: return null
        if (legacy.isNotEmpty()) return legacy
        return TranscriptPartTable.selectAll().where { TranscriptPartTable.ticketId eq ticketId }
            .orderBy(TranscriptPartTable.position).joinToString("") { it[TranscriptPartTable.content] }
    }

    /** A staff-reviewed removal for legacy transcripts and other messages without reliable attribution. */
    suspend fun removeReviewed(ticketId: Long, staffId: Long): Boolean {
        val reservation = reserve(ticketId) ?: return false
        return reservation.use { removeIdle(ticketId, staffId) }
    }

    private suspend fun removeIdle(ticketId: Long, staffId: Long): Boolean =
        AuditedTransactions(database).write(Actor.Staff(staffId), Reason("Reviewed transcript erasure")) { scope ->
            val row = TicketTable.selectAll().where { TicketTable.id eq ticketId }.forUpdate().singleOrNull()
            if (row == null || row[TicketTable.status] != TicketStatus.CLOSED.name ||
                row[TicketTable.transcriptState] == TranscriptState.PENDING.name ||
                TicketTranscriptTable.deleteWhere { TicketTranscriptTable.ticketId eq ticketId } == 0
            ) {
                scope.noChange()
                return@write false
            }
            scope.record(
                AuditAction("ticket.erase_transcript"),
                AuditTarget(AuditTargetKind.USER, row[TicketTable.openerSubject]),
                before = Snapshot(mapOf("ticket" to ticketId.toString())),
            )
            true
        }

    suspend fun state(ticketId: Long): TranscriptState? = database.transaction {
        TicketTable.selectAll().where { TicketTable.id eq ticketId }.singleOrNull()?.get(TicketTable.transcriptState)?.let(TranscriptState::valueOf)
    }

    suspend fun purgeBefore(before: Instant): Int = retention.withLock {
        purgeIdle(before, synchronized(delivering) { delivering.toList() })
    }

    /** Lock pending tickets before deleting text, so a concurrent save cannot restart retention. */
    private suspend fun purgeIdle(before: Instant, busy: List<Long>): Int = database.transaction {
        val horizon = before.atOffset(ZoneOffset.UTC)
        val oldBodies = TicketTranscriptTable.select(TicketTranscriptTable.ticketId).where { TicketTranscriptTable.createdAt less horizon }
        TicketTable.update({
            (TicketTable.id notInList busy) and (TicketTable.transcriptState eq TranscriptState.PENDING.name) and
                ((TicketTable.closedAt less horizon) or (TicketTable.id inSubQuery oldBodies))
        }) {
            it[transcriptState] = TranscriptState.UNDELIVERABLE.name
        }
        val oldTickets = TicketTable.select(TicketTable.id).where { TicketTable.closedAt less horizon }
        TicketTranscriptTable.deleteWhere { (ticketId notInList busy) and ((createdAt less horizon) or (ticketId inSubQuery oldTickets)) }
    }

    /** Moves a PENDING transcript to [state]; false when it was not PENDING, so a finish that lost a race records nothing twice. */
    suspend fun settle(ticketId: Long, state: TranscriptState): Boolean = database.transaction {
        TicketTable.update({ (TicketTable.id eq ticketId) and (TicketTable.transcriptState eq TranscriptState.PENDING.name) }) {
            it[transcriptState] = state.name
        } > 0
    }
}
