package gg.aquatic.bot.audit

/** What a change was about. For [AuditTargetKind.USER] the id is the pseudonymous subject id, never a Discord id. */
data class AuditTarget(val kind: AuditTargetKind, val id: Long)
