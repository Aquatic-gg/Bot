package gg.aquatic.bot.testkit

import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditEvent
import gg.aquatic.bot.panel.audit.PanelAuditTrail
import java.util.concurrent.CopyOnWriteArrayList

class RecordingAuditTrail : PanelAuditTrail {
    val events = CopyOnWriteArrayList<PanelAuditEvent>()

    override suspend fun record(event: PanelAuditEvent) {
        events += event
    }

    fun actions(): List<PanelAuditAction> = events.map { it.action }

    fun of(action: PanelAuditAction): List<PanelAuditEvent> = events.filter { it.action == action }
}
