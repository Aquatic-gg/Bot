package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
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
 * reported once a day. The member who asked never sees any of it.
 */
class ClaimFlags(
    private val audited: AuditedTransactions,
    private val channel: ReviewChannel,
    private val clock: Clock,
    private val burst: AuditBurstLimit = AuditBurstLimit(clock, BURST_PER_MINUTE, "claim conflicts", LoggerFactory.getLogger(ClaimFlags::class.java)),
) {
    private val logger = LoggerFactory.getLogger(ClaimFlags::class.java)
    private val reported = ConcurrentHashMap<Pair<PaymentRef, Long>, Instant>()

    /** [holderId] already holds [payment]; [claimantId] asked for it. */
    suspend fun conflict(payment: PaymentRef, claimantId: Long, holderId: Long, productId: Long?) {
        if (!firstSighting(payment, claimantId)) return
        if (burst.admit()) {
            audited.write(ACTOR, REASON) { scope ->
                scope.record(
                    ACTION,
                    AuditTarget(AuditTargetKind.USER, scope.subject(claimantId)),
                    after = Snapshot(
                        mapOf(
                            "marketplace" to payment.marketplace.name,
                            "payment" to payment.reference,
                            "product" to productId?.toString(),
                            "holder" to scope.pseudonym(holderId),
                        ),
                    ),
                    affected = claimantId,
                )
            }
        }
        try {
            channel.postFlag(ClaimFlag(payment.marketplace, payment.reference, claimantId, holderId))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not post the claim conflict of {} payment {}", payment.marketplace, payment.reference, failure)
        }
    }

    private fun firstSighting(payment: PaymentRef, claimantId: Long): Boolean {
        val now = clock.instant()
        if (reported.size >= MAX_REMEMBERED) reported.values.removeIf { Duration.between(it, now) >= DEDUPE }
        if (reported.size >= MAX_REMEMBERED) return false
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
        val ACTOR = Actor.System("verify")
        val ACTION = AuditAction("verify.claim_conflict")
        val REASON = checkNotNull(Reason.parse("payment claimed by another member"))
    }
}
