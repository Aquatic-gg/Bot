package gg.aquatic.bot.audit

/**
 * What a change was about. For [AuditTargetKind.USER] the id is the pseudonymous subject id, never a Discord id; for
 * [AuditTargetKind.ACCESS] (a sign-in or sign-out) there is no object, so the id is 0.
 */
data class AuditTarget(val kind: AuditTargetKind, val id: Long)
