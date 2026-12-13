package gg.aquatic.bot.panel.audit

import gg.aquatic.bot.panel.session.StaffSession
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock

/** Stamps events and keeps a failing [StaffAuditTrail] from reaching the request. */
class PanelAuditor(private val trail: StaffAuditTrail, private val clock: Clock) {
    private val logger = LoggerFactory.getLogger(PanelAuditor::class.java)

    suspend fun record(
        action: StaffAuditAction,
        outcome: StaffAuditOutcome,
        path: String,
        actorId: Long? = null,
        roleIds: Set<Long> = emptySet(),
        detail: String = "",
        subjectId: Long? = null,
    ) {
        val event = StaffAuditEvent.of(clock.instant(), actorId, roleIds, action, outcome, path, detail, subjectId)
        try {
            trail.record(event)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.error("Panel audit trail failed for {}", action.key, failure)
        }
    }

    suspend fun record(
        action: StaffAuditAction,
        outcome: StaffAuditOutcome,
        path: String,
        staff: StaffSession,
        detail: String = "",
        subjectId: Long? = null,
    ) = record(action, outcome, path, staff.userId, staff.roleIds, detail, subjectId)
}
