package gg.aquatic.bot.panel.audit

/**
 * Where panel events go. The default only logs; the single place to plug a persistent writer is `BotApplication`.
 * Implementations must not throw: the panel catches and logs a failure and carries on, so an audit outage never
 * blocks staff, and they must not block a thread.
 */
fun interface PanelAuditTrail {
    suspend fun record(event: PanelAuditEvent)
}
