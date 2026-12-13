package gg.aquatic.bot.panel.audit

import gg.aquatic.bot.panel.session.StaffSession
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock

/** Stamps events and keeps a failing [PanelAuditTrail] from reaching the request. */
class PanelAuditor(private val trail: PanelAuditTrail, private val clock: Clock) {
    private val logger = LoggerFactory.getLogger(PanelAuditor::class.java)

    suspend fun record(
        action: PanelAuditAction,
        outcome: PanelAuditOutcome,
        path: String,
        actorId: Long? = null,
        roleIds: Set<Long> = emptySet(),
        detail: String = "",
        subjectId: Long? = null,
    ) {
        val event = PanelAuditEvent.of(clock.instant(), actorId, roleIds, action, outcome, path, detail, subjectId)
        try {
            trail.record(event)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.error("Panel audit trail failed for {}", action.key, failure)
        }
    }

    suspend fun record(
        action: PanelAuditAction,
        outcome: PanelAuditOutcome,
        path: String,
        staff: StaffSession,
        detail: String = "",
        subjectId: Long? = null,
    ) = record(action, outcome, path, staff.userId, staff.roleIds, detail, subjectId)
}
