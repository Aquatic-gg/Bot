package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.privacy.ErasedPaymentTable
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.verify.review.ClaimFlag
import gg.aquatic.bot.verify.review.ReviewChannel
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place a payment claimed by two members is reported: an audit entry on the claimant and a flag in the staff channel.
 * A stranger can cause this at will, so the entries are capped per minute and the same member naming the same payment is
 * reported once a day. The member who asked never sees any of it. What was reported is remembered in memory only: a restart
 * forgets it, and past 10,000 conflicts of the last day a new one is dropped, with a log line every ten minutes.
 */
class ClaimFlags(
    private val audited: AuditedTransactions,
    private val channel: ReviewChannel,
    private val clock: Clock,
    private val operations: MemberOperations,
    private val burst: AuditBurstLimit = AuditBurstLimit(clock, BURST_PER_MINUTE, "claim conflicts", LoggerFactory.getLogger(ClaimFlags::class.java)),
) {
    private val logger = LoggerFactory.getLogger(ClaimFlags::class.java)
    private val reported = ConcurrentHashMap<Pair<PaymentRef, Long>, Instant>()

    @Volatile
    private var lastDropLogged: Instant = Instant.MIN

    /** [holderId] already holds [payment]; [claimantId] asked for it. */
    suspend fun conflict(payment: PaymentRef, claimantId: Long, holderId: Long, productId: Long?, claimantSubject: Long) {
        val operation = operations.enter(claimantId, holderId) ?: return
        operation.use { report(payment, claimantId, holderId, productId, claimantSubject) }
    }

    private suspend fun report(payment: PaymentRef, claimantId: Long, holderId: Long, productId: Long?, claimantSubject: Long) {
        if (!firstSighting(payment, claimantId)) return
        if (!canReport(payment, claimantId, holderId, productId, claimantSubject)) return
        try {
            channel.postFlag(ClaimFlag(payment.marketplace, payment.reference, claimantId, holderId))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not post a {} claim conflict ({})", payment.marketplace, failure.javaClass.simpleName)
        }
    }

    private suspend fun canReport(payment: PaymentRef, claimantId: Long, holderId: Long, productId: Long?, claimantSubject: Long): Boolean {
        val record = burst.admit()
        try {
            return audited.write(ACTOR, REASON) { scope ->
                // Either party could have been erased since the claim transaction finished.
                scope.tx.exec("LOCK TABLE erased_payments IN ROW SHARE MODE")
                if (Subjects.existing(scope.tx, claimantId) != claimantSubject || ErasedPaymentTable.contains(scope.tx, payment)) {
                    scope.noChange()
                    return@write false
                }
                if (!record) {
                    scope.noChange()
                    return@write true
                }
                scope.recordResolved(
                    ACTION,
                    AuditTarget(AuditTargetKind.USER, claimantSubject),
                    after = Snapshot(
                        mapOf(
                            "marketplace" to payment.marketplace.name,
                            "product" to productId?.toString(),
                            "holder" to scope.pseudonym(holderId),
                        ),
                    ),
                    affectedId = claimantSubject,
                )
                true
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Withheld a {} claim conflict after a database failure ({})", payment.marketplace, failure.javaClass.simpleName)
            return false
        }
    }

    private fun firstSighting(payment: PaymentRef, claimantId: Long): Boolean {
        val now = clock.instant()
        if (reported.size >= MAX_REMEMBERED) reported.values.removeIf { Duration.between(it, now) >= DEDUPE }
        if (reported.size >= MAX_REMEMBERED) {
            if (Duration.between(lastDropLogged, now) >= DROP_LOG_EVERY) {
                lastDropLogged = now
                logger.warn("Claim conflicts are not reported while {} of the last day are remembered", MAX_REMEMBERED)
            }
            return false
        }
        var first = false
        reported.compute(payment to claimantId) { _, at ->
            if (at == null || Duration.between(at, now) >= DEDUPE) {
                first = true
                now
            } else {
                at
            }
        }
        return first
    }

    private companion object {
        const val BURST_PER_MINUTE = 20
        const val MAX_REMEMBERED = 10_000
        val DEDUPE: Duration = Duration.ofHours(24)
        val DROP_LOG_EVERY: Duration = Duration.ofMinutes(10)
        val ACTOR = Actor.System("verify")
        val ACTION = AuditAction("verify.claim_conflict")
        val REASON = checkNotNull(Reason.parse("payment claimed by another member"))
    }
}
