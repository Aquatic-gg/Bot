package gg.aquatic.bot.audit

import java.time.OffsetDateTime

/** One recorded change. [actor] is null when the staff member's Discord id has since been erased. */
data class AuditEntry(
    val id: Long,
    val occurredAt: OffsetDateTime,
    val actor: Actor?,
    val action: AuditAction,
    val target: AuditTarget,
    val affectedSubject: Long?,
    val reason: String,
    val before: Snapshot?,
    val after: Snapshot?,
)

/** The names, sorted, of the snapshot keys that differ between before and after; never their values. */
fun AuditEntry.changedKeys(): List<String> {
    val old = before?.values.orEmpty()
    val new = after?.values.orEmpty()
    return (old.keys + new.keys).filter { old[it] != new[it] || (it in old) != (it in new) }.sorted()
}
