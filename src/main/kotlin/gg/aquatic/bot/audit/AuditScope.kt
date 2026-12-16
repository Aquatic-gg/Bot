package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert

/**
 * The proof that a write is audited: only [AuditedTransactions.write] creates one, and every domain write takes it.
 * Entries go through [tx], so they commit or roll back together with the change.
 */
class AuditScope internal constructor(
    val tx: JdbcTransaction,
    private val actor: Actor,
    private val reason: Reason,
) {
    internal var recorded = 0
        private set

    internal var declaredNoChange = false
        private set

    private var staffSubject: Long? = null

    private val commitHooks = mutableListOf<suspend () -> Unit>()

    /** Runs [action] once the transaction has committed; a rolled-back write never runs it. */
    fun afterCommit(action: suspend () -> Unit) {
        commitHooks += action
    }

    /** A write that found nothing to change says so, so that recording no entry is not mistaken for a caller's bug. */
    fun noChange() {
        declaredNoChange = true
    }

    internal fun commitActions(): List<suspend () -> Unit> = commitHooks.toList()

    /** How a snapshot names a person: the subject id, which stays valid after the Discord id is erased. */
    fun pseudonym(discordUserId: Long): String = "subject:${subjectOf(discordUserId)}"

    /** The subject id of [discordUserId], the id of a [AuditTargetKind.USER] target. */
    fun subject(discordUserId: Long): Long = subjectOf(discordUserId)

    /** [affected] is a Discord user id; it is stored as a pseudonymous subject, created on first use. */
    fun record(
        action: AuditAction,
        target: AuditTarget,
        before: Snapshot? = null,
        after: Snapshot? = null,
        affected: Long? = null,
    ) {
        recordResolved(action, target, before, after, affected?.let(::subjectOf))
    }

    /** A deferred access record must keep the original pseudonym even if the mapping has since been erased. */
    internal fun recordResolved(
        action: AuditAction,
        target: AuditTarget,
        before: Snapshot? = null,
        after: Snapshot? = null,
        affectedId: Long?,
        recordedActor: Long? = null,
    ) {
        val actorId = (actor as? Actor.Staff)?.let { staff ->
            recordedActor ?: staffSubject ?: subjectOf(staff.discordUserId).also { staffSubject = it }
        }
        val actorSourceText = (actor as? Actor.System)?.source
        val reasonText = reason.text
        tx.run {
            AuditTable.insert {
                it[actorKind] = if (actor is Actor.Staff) STAFF else SYSTEM
                it[actorSubject] = actorId
                it[actorSource] = actorSourceText
                it[AuditTable.action] = action.value
                it[targetKind] = target.kind.name
                it[targetId] = target.id
                it[affectedSubject] = affectedId
                it[AuditTable.reason] = reasonText
                it[beforeState] = before?.toJson()
                it[afterState] = after?.toJson()
            }
        }
        recorded++
    }

    private fun subjectOf(discordUserId: Long): Long = Subjects.idOf(tx, discordUserId)

    private companion object {
        const val STAFF = "STAFF"
        const val SYSTEM = "SYSTEM"
    }
}
