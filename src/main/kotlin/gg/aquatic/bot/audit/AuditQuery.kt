package gg.aquatic.bot.audit

import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * The one read path of the signed audit search. The read is recorded as a staff access from in here, naming only the kinds
 * of filter used, never the ids searched for. A failing trail is logged and does not refuse the read, the contract of
 * [StaffAuditTrail].
 */
class AuditQuery(
    private val log: AuditLog,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(AuditQuery::class.java)

    /** [path] is the route template the access is recorded under. */
    suspend fun search(actor: Actor.Staff, roleIds: Set<Long>, filter: AuditFilter, limit: Int, before: Long?, path: String): AuditSlice {
        val (slice, subjects) = log.searchWithSubjects(filter, limit, before, actor.discordUserId)
        val kinds = listOfNotNull(
            "user".takeIf { filter.userId != null },
            "product".takeIf { filter.productId != null },
            "actor".takeIf { filter.actorId != null },
        ).joinToString(",")
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), actor.discordUserId, roleIds, StaffAuditAction.AUDIT_READ, StaffAuditOutcome.SUCCEEDED, path,
                    detail = kinds, subjectId = filter.userId, subjects = subjects,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", StaffAuditAction.AUDIT_READ.key, actor.discordUserId, failure)
        }
        return slice
    }
}
