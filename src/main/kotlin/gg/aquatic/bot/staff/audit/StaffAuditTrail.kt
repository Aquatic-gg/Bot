package gg.aquatic.bot.staff.audit

/**
 * Where panel events go: `DatabaseStaffAuditTrail` in production, a log line when the database does not answer.
 * Implementations must not throw: the panel catches and logs a failure and carries on, so an audit outage never
 * blocks staff, and they must not block a thread.
 */
fun interface StaffAuditTrail {
    suspend fun record(event: StaffAuditEvent)
}
