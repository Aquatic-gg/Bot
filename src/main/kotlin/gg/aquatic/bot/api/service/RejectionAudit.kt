package gg.aquatic.bot.api.service

import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Audits API calls (write and read) that were refused before they changed or revealed anything. Unsigned calls cost the
 * sender nothing, so at most [LIMIT] entries are written a minute for both kinds together; the rest are counted and
 * the count is logged. A failing audit never changes
 * the answer the caller gets.
 */
class RejectionAudit(private val trail: StaffAuditTrail, private val clock: Clock) : ScheduledJob {
    override val name = "api-rejection-audit"
    override val interval: Duration = 30.seconds

    private val logger = LoggerFactory.getLogger(RejectionAudit::class.java)
    private val limit = AuditBurstLimit(clock, LIMIT, "refused API calls", logger)

    /**
     * A call refused before its sender is known (bad signature, stale timestamp, unknown key, a replay, `rate_limited` over a
     * budget, `payload_too_large` over the body cap); the entry has no staff actor.
     */
    suspend fun rejected(path: String, code: String) = record(StaffAuditAction.API_WRITE_REJECTED, null, path, code)

    /** A signed read call refused for its signature, timestamp, key or as a replay; same burst limit as [rejected]. */
    suspend fun readRejected(path: String, code: String) = record(StaffAuditAction.API_READ_REJECTED, null, path, code)

    /** A correctly signed write call for a staff member who lacks the permission the route needs (`missing_permission`) or has left the server (`not_staff`). */
    suspend fun denied(path: String, actorId: Long, code: String) = record(StaffAuditAction.API_WRITE_DENIED, actorId, path, code)

    /** A correctly signed read call refused for a staff member: the same codes as [denied], and `limit_exceeded` for a page over the limit. */
    suspend fun readDenied(path: String, actorId: Long, code: String) = record(StaffAuditAction.API_READ_DENIED, actorId, path, code)

    private suspend fun record(action: StaffAuditAction, actorId: Long?, path: String, code: String) {
        if (!limit.admit()) return
        try {
            trail.record(StaffAuditEvent.of(clock.instant(), actorId, emptySet(), action, StaffAuditOutcome.DENIED, path, code))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("The audit entry of a refused API call ({}) could not be recorded", action.key, e)
        }
    }

    /** Logs the count of a window that has closed even when no further refusal arrives to close it. */
    override suspend fun run() = limit.closeWindowIfOver()

    companion object {
        const val LIMIT = 20
    }
}
