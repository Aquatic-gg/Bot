package gg.aquatic.bot.testkit

import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import java.util.concurrent.CopyOnWriteArrayList

class RecordingAuditTrail : StaffAuditTrail {
    val events = CopyOnWriteArrayList<StaffAuditEvent>()

    override suspend fun record(event: StaffAuditEvent) {
        events += event
    }

    fun actions(): List<StaffAuditAction> = events.map { it.action }

    fun of(action: StaffAuditAction): List<StaffAuditEvent> = events.filter { it.action == action }
}
