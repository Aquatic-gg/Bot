package gg.aquatic.bot.staff.audit

/**
 * Where staff access events (panel and API) go: `DatabaseStaffAuditTrail` in production, a log line when the database
 * does not answer. Implementations must not throw: the caller catches and logs a failure and carries on, so an audit
 * outage never blocks staff, and they must not block a thread.
 */
fun interface StaffAuditTrail {
    suspend fun record(event: StaffAuditEvent)
}
