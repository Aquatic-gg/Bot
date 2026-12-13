package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.Database

/** The only way to change audited data: the change and its audit entries share one transaction. */
class AuditedTransactions(private val database: Database) {
    /**
     * A block that records no entry is a bug in the caller, so it fails and its changes roll back, unless a write
     * declared through [AuditScope.noChange] that it had nothing to change.
     */
    suspend fun <T> write(actor: Actor, reason: Reason, block: (AuditScope) -> T): T {
        val (result, afterCommit) = database.transaction {
            val scope = AuditScope(this, actor, reason)
            val result = block(scope)
            check(scope.recorded > 0 || scope.declaredNoChange) { "A write by $actor recorded no audit entry" }
            result to scope.commitActions()
        }
        afterCommit.forEach { it() }
        return result
    }
}
