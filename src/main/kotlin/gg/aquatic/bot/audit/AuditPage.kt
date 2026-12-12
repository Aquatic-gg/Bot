package gg.aquatic.bot.audit

/** The newest [entries] of a history, oldest first, and how many older ones exist beyond them. */
data class AuditPage(val entries: List<AuditEntry>, val older: Long)
