package gg.aquatic.bot.privacy

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.ticket.TranscriptErasure
import gg.aquatic.bot.ticket.TranscriptStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.ZoneOffset

class ErasureService(
    private val database: Database,
    private val clock: Clock = Clock.systemUTC(),
    private val clearPending: (Long) -> Unit = {},
    private val reconcile: ReconcileTrigger = ReconcileTrigger.None,
) {
    private val audited = AuditedTransactions(database)
    internal val operations = MemberOperations()
    internal val transcripts = TranscriptStore(database)

    suspend fun request(userId: Long): Long = database.transaction {
        require(userId > 0)
        exec("SELECT pg_advisory_xact_lock(?)", listOf(LongColumnType() to userId)) { it.next() }
        val at = now()
        val previous = ErasureRequestTable.selectAll().where { ErasureRequestTable.userId eq userId }.forUpdate().singleOrNull()
        if (previous != null) {
            if (previous[ErasureRequestTable.expiresAt] > at) return@transaction previous[ErasureRequestTable.id]
            ErasureRequestTable.deleteWhere { ErasureRequestTable.userId eq userId }
        }
        ErasureRequestTable.insert {
            it[ErasureRequestTable.userId] = userId
            it[expiresAt] = at.plusDays(1)
        }[ErasureRequestTable.id]
    }

    suspend fun subjectOf(requestId: Long): Long? = database.transaction {
        ErasureRequestTable.selectAll().where {
            (ErasureRequestTable.id eq requestId) and (ErasureRequestTable.expiresAt greater now())
        }.singleOrNull()?.get(ErasureRequestTable.userId)
    }

    suspend fun purgeExpired() {
        database.transaction {
            ErasureRequestTable.deleteWhere { ErasureRequestTable.expiresAt lessEq now() }
            ErasureCutoffTable.purge(this, now())
        }
    }

    suspend fun confirm(requestId: Long, staffId: Long, reviewed: Boolean): ErasureResult {
        require(staffId > 0)
        if (!reviewed) return ErasureResult.REVIEW_REQUIRED
        currentCoroutineContext().ensureActive()
        // A cancelled dispatcher return after a successful JDBC commit must still enqueue reconciliation.
        return withContext(NonCancellable) { confirmAccepted(requestId, staffId) }
    }

    private suspend fun confirmAccepted(requestId: Long, staffId: Long): ErasureResult {
        // The request lock serializes repeat confirmations. Keep the reservation through commit,
        // even when the caller is cancelled during JDBC or the transaction is retried.
        var reservation: AutoCloseable? = null
        try {
            return confirmLocked(requestId, staffId) { userId ->
                if (reservation == null) {
                    reservation = operations.beginErasure(userId)
                    if (reservation != null) clearPending(userId)
                }
                reservation != null
            }
        } finally {
            reservation?.close()
        }
    }

    private suspend fun confirmLocked(requestId: Long, staffId: Long, reserve: (Long) -> Boolean): ErasureResult {
        return audited.write(Actor.Staff(staffId), Reason("Member requested data erasure")) { scope ->
            fun unchanged(result: ErasureResult): ErasureResult {
                scope.noChange()
                return result
            }

            val row = ErasureRequestTable.selectAll().where { ErasureRequestTable.id eq requestId }.forUpdate().singleOrNull()
                ?: return@write unchanged(ErasureResult.INVALID)
            val userId = row[ErasureRequestTable.userId]
            if (userId == staffId) return@write unchanged(ErasureResult.SELF)
            if (!reserve(userId)) return@write unchanged(ErasureResult.BLOCKED)
            lockWrites(scope.tx)
            val at = now()
            if (row[ErasureRequestTable.expiresAt] <= at) return@write unchanged(ErasureResult.INVALID)
            val data = ErasureData(scope.tx, userId)
            if (data.hasOpenCases(at) || transcripts.sendingFor(scope.tx, userId)) return@write unchanged(ErasureResult.BLOCKED)

            val subject = scope.subject(userId)
            scope.record(AuditAction("privacy.erase"), AuditTarget(AuditTargetKind.USER, subject), affected = userId)
            data.erase(subject, at)
            ErasureCutoffTable.remember(scope.tx, userId, at)
            TranscriptErasure.erase(scope.tx, subject, userId)
            SubjectTable.update({ SubjectTable.id eq subject }) { it[discordUserId] = null }
            ErasureRequestTable.deleteWhere { ErasureRequestTable.id eq requestId }
            // After unlinking the holder, an expiry sweep can no longer find whose roles need removing.
            scope.afterCommit { reconcile.enqueue(userId) }
            ErasureResult.ERASED
        }
    }

    private fun now() = clock.instant().atOffset(ZoneOffset.UTC)

    // Only on staff confirmation. Row locks cannot protect an absent entitlement from a simultaneous insert.
    // Readers continue, and contention aborts the transaction instead of waiting behind a long-running writer.
    private fun lockWrites(tx: JdbcTransaction) {
        tx.exec("SET LOCAL lock_timeout = '2s'")
        tx.exec(
            """
            LOCK TABLE erased_payments, subjects, licenses, product_access_policy, subuser_grants, punishments,
                marketplace_purchases, verification_reviews, tickets, ticket_transcripts, ticket_transcript_parts
            IN EXCLUSIVE MODE
            """.trimIndent(),
        )
    }
}
