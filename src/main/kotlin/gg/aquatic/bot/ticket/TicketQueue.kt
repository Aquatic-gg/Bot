package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.staff.MemberNames
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * The one read path of the signed ticket queue. A page is one transaction for the rows and their products, then one batched
 * name lookup outside it; a lookup that fails leaves the names null and never fails the page. The read is recorded as a
 * staff access from in here, naming only the kinds of filter used. A failing trail is logged and does not refuse the read,
 * the contract of [StaffAuditTrail].
 */
class TicketQueue(
    private val database: Database,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
    private val names: MemberNames,
    /** The guild the channel links of the queue point into. */
    val guildId: Long,
) {
    private val logger = LoggerFactory.getLogger(TicketQueue::class.java)

    /** [limit] tickets at most, newest first, ids below [before]. [path] is the route template the access is recorded under. */
    suspend fun list(actor: Actor.Staff, roleIds: Set<Long>, filter: TicketQueueFilter, before: Long?, limit: Int, path: String): TicketPage {
        val (rows, products) = database.transaction {
            val read = TicketStore.queuePage(this, filter, before, limit + 1)
            val ids = read.map { it.productId }.toSet()
            val refs = if (ids.isEmpty()) {
                emptyMap()
            } else {
                ProductTable.selectAll().where { ProductTable.id inList ids }
                    .associate { it[ProductTable.id] to UserProfile.ProductRef(it[ProductTable.id], it[ProductTable.slug], it[ProductTable.name]) }
            }
            read to refs
        }
        val shown = rows.take(limit)
        val resolved = resolve(shown.flatMap { listOfNotNull(it.openerDiscordId, it.claimerDiscordId) }.toSet())
        val page = TicketPage(
            tickets = shown.map { row ->
                TicketPage.Entry(
                    id = row.id,
                    state = row.state,
                    product = products.getValue(row.productId),
                    categoryId = row.categoryId,
                    opener = TicketPage.Member(row.openerDiscordId, row.openerDiscordId?.let(resolved::get)),
                    assignee = if (row.claimed) TicketPage.Member(row.claimerDiscordId, row.claimerDiscordId?.let(resolved::get)) else null,
                    openedAt = row.openedAt,
                    lastActivityAt = row.lastActivityAt,
                    threadId = row.threadId,
                )
            },
            nextBefore = if (rows.size > limit) shown.last().id else null,
        )
        record(actor, roleIds, filter, path)
        return page
    }

    private suspend fun resolve(ids: Set<Long>): Map<Long, String> {
        if (ids.isEmpty()) return emptyMap()
        return try {
            names.names(ids)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The display names of {} ticket members could not be read", ids.size, failure)
            emptyMap()
        }
    }

    private suspend fun record(actor: Actor.Staff, roleIds: Set<Long>, filter: TicketQueueFilter, path: String) {
        val kinds = listOfNotNull(
            "state",
            "id".takeIf { filter.ticketId != null },
            "opener".takeIf { filter.openerId != null },
            "product".takeIf { filter.productId != null },
            "category".takeIf { filter.categoryId != null },
            "assignee".takeIf { filter.assigneeId != null },
            "older_than".takeIf { filter.openedBefore != null },
        ).joinToString(",")
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), actor.discordUserId, roleIds, StaffAuditAction.TICKET_LIST, StaffAuditOutcome.SUCCEEDED, path,
                    detail = kinds,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", StaffAuditAction.TICKET_LIST.key, actor.discordUserId, failure)
        }
    }
}
