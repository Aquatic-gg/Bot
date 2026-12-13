package gg.aquatic.bot.audit

/** The newest [entries] of a history, oldest first, and how many older ones exist beyond them. */
data class AuditPage(val entries: List<AuditEntry>, val older: Long) {
    companion object {
        /**
         * The count and the entries come from two statements under READ COMMITTED, so a purge between them can leave
         * fewer rows in total than were read; the older count is then zero, never negative.
         */
        fun of(entries: List<AuditEntry>, total: Long): AuditPage = AuditPage(entries, (total - entries.size).coerceAtLeast(0))
    }
}
