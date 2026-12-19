package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.staff.MemberDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.ticket.TicketTable
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant

/**
 * Finds members for the website admin by the start of a Discord name or id. A member is only ever returned when the database
 * still holds their Discord id, so an erased member is never listed even if Discord still knows the name. The read is recorded
 * as a staff access naming only the kinds of match tried, never the query. A failing trail is logged and does not refuse the
 * read, the contract of [StaffAuditTrail].
 */
class MemberSearch(
    private val database: Database,
    private val directory: MemberDirectory,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(MemberSearch::class.java)

    /**
     * Up to [RESULT_LIMIT] members whose name or id starts with [query], newest activity first. Null when Discord could not
     * answer a name query; a query of digits still finds ids when it could not. [path] is the route template the access is recorded under.
     */
    suspend fun search(actor: Actor.Staff, roleIds: Set<Long>, query: String, path: String): List<MemberMatch>? {
        val digits = query.all { it in '0'..'9' }
        val found = directory.search(query, DISCORD_LIMIT)
        if (found == null && !digits) return null
        val byId = found.orEmpty().associateBy { it.id }
        val ranges = if (digits) idRanges(query) else emptyList()
        val ranked = if (byId.isEmpty() && ranges.isEmpty()) emptyList() else rank(byId.keys, ranges)
        val missing = ranked.map { it.first }.filter { it !in byId }.toSet()
        val cards = if (missing.isEmpty()) emptyMap() else directory.cards(missing)
        val matches = ranked.map { (discordId, activity) ->
            val card = byId[discordId] ?: cards[discordId]
            MemberMatch(discordId, card?.name, card?.avatarUrl, activity)
        }
        record(actor, roleIds, kinds(digits, found != null), path)
        return matches
    }

    private suspend fun rank(nameIds: Set<Long>, ranges: List<LongRange>): List<Pair<Long, Instant?>> = database.transaction {
        val conditions = buildList<Op<Boolean>> {
            if (nameIds.isNotEmpty()) add(SubjectTable.discordUserId inList nameIds)
            ranges.forEach { add(SubjectTable.discordUserId.between(it.first, it.last)) }
        }
        val subjects = SubjectTable.selectAll().where { conditions.reduce { left, right -> left or right } }
            .orderBy(SubjectTable.discordUserId)
            .limit(CANDIDATE_LIMIT)
            .mapNotNull { row -> row[SubjectTable.discordUserId]?.let { row[SubjectTable.id] to it } }
        if (subjects.isEmpty()) return@transaction emptyList()
        val subjectIds = subjects.map { it.first }
        val lastTicket = TicketTable.lastActivityAt.max()
        val ticketActivity = TicketTable.select(TicketTable.openerSubject, lastTicket)
            .where { TicketTable.openerSubject inList subjectIds }
            .groupBy(TicketTable.openerSubject)
            .associate { it[TicketTable.openerSubject] to it[lastTicket]?.toInstant() }
        val lastAudit = AuditTable.occurredAt.max()
        val auditActivity = AuditTable.select(AuditTable.affectedSubject, lastAudit)
            .where { AuditTable.affectedSubject inList subjectIds }
            .groupBy(AuditTable.affectedSubject)
            .mapNotNull { row -> row[AuditTable.affectedSubject]?.let { it to row[lastAudit]?.toInstant() } }
            .toMap()
        subjects
            .map { (subjectId, discordId) -> discordId to listOfNotNull(ticketActivity[subjectId], auditActivity[subjectId]).maxOrNull() }
            .sortedWith(compareByDescending<Pair<Long, Instant?>> { it.second ?: Instant.MIN }.thenByDescending { it.first })
            .take(RESULT_LIMIT)
    }

    private suspend fun record(actor: Actor.Staff, roleIds: Set<Long>, kinds: String, path: String) {
        try {
            trail.record(
                StaffAuditEvent.of(clock.instant(), actor.discordUserId, roleIds, StaffAuditAction.MEMBER_SEARCH, StaffAuditOutcome.SUCCEEDED, path, detail = kinds),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", StaffAuditAction.MEMBER_SEARCH.key, actor.discordUserId, failure)
        }
    }

    private fun kinds(digits: Boolean, discordAnswered: Boolean): String =
        listOfNotNull("name".takeIf { discordAnswered }, "id".takeIf { digits }).joinToString(",")

    internal companion object {
        const val RESULT_LIMIT = 10
        private const val DISCORD_LIMIT = 100
        private const val CANDIDATE_LIMIT = 200
        private const val MAX_ID_DIGITS = 19

        /**
         * The id intervals a prefix of digits stands for, one per id length up to a snowflake's 19 digits. Ids never start with
         * a zero, so such a prefix matches none; an interval past the range of a Long is cut at it or dropped.
         */
        internal fun idRanges(prefix: String): List<LongRange> {
            if (prefix.length > MAX_ID_DIGITS || prefix.startsWith('0')) return emptyList()
            val base = prefix.toLongOrNull() ?: return emptyList()
            return (prefix.length..MAX_ID_DIGITS).mapNotNull { length ->
                val span = power(length - prefix.length) ?: return@mapNotNull null
                try {
                    val low = Math.multiplyExact(base, span)
                    val high = try {
                        Math.addExact(low, span - 1)
                    } catch (_: ArithmeticException) {
                        Long.MAX_VALUE
                    }
                    low..high
                } catch (_: ArithmeticException) {
                    null
                }
            }
        }

        private fun power(exponent: Int): Long? {
            var result = 1L
            repeat(exponent) {
                result = try {
                    Math.multiplyExact(result, 10L)
                } catch (_: ArithmeticException) {
                    return null
                }
            }
            return result
        }
    }
}
