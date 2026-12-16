package gg.aquatic.bot.staff.audit

import org.slf4j.LoggerFactory

class LoggingStaffAuditTrail : StaffAuditTrail {
    private val logger = LoggerFactory.getLogger("gg.aquatic.bot.staff.audit")

    override suspend fun record(event: StaffAuditEvent) {
        logger.info(
            "at={} authenticated={} action={} outcome={} detail={}",
            event.at, event.actorId != null, event.action.key, event.outcome, event.detail,
        )
    }
}
