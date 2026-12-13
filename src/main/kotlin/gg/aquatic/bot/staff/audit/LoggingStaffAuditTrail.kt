package gg.aquatic.bot.staff.audit

import org.slf4j.LoggerFactory

class LoggingStaffAuditTrail : StaffAuditTrail {
    private val logger = LoggerFactory.getLogger("gg.aquatic.bot.panel.audit")

    override suspend fun record(event: StaffAuditEvent) {
        logger.info(
            "at={} actor={} roles={} action={} outcome={} path={} detail={} subject={}",
            event.at, event.actorId ?: "-", event.roleIds.sorted().joinToString(","), event.action.key,
            event.outcome, event.path, event.detail, event.subjectId ?: "-",
        )
    }
}
