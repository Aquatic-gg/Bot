package gg.aquatic.bot.verify.review

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.LicenseResult
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.privacy.ErasedPaymentTable
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.Blacklist
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.punishment.VerificationVerdict
import gg.aquatic.bot.text.LineCut
import gg.aquatic.bot.verify.ClaimFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * The manual fallback of `/verify`: a member's proof becomes a review staff approve or deny. An approval is one audited write
 * under the review row, then the payment's lock, then the license rows, so two staff members or a staff approval and a
 * marketplace claim of the same payment take turns. An approval never writes a purchase row: the poller would not find the
 * purchase and take the license back.
 *
 * The blacklist is asked before the write, as the purchase linker does. [PunishmentStore.blacklisted] could be asked inside
 * the write, but only the punishment writers' own locks would make that answer final, and those are not this service's to
 * take; so a blacklisting that commits in the milliseconds between the answer and the write does not stop that one approval.
 * Staff can revoke the license, and a refund still blacklists the payment for the next claim.
 *
 * A manual review names its payment the way the marketplace's purchases do (the provider derives it from the member's own
 * id), so a payment claimed on one route is claimed on the other.
 */
class ReviewService(
    private val audited: AuditedTransactions,
    private val store: ReviewStore,
    private val links: PurchaseLinks,
    private val licenseService: LicenseService,
    private val licenseStore: LicenseStore,
    blacklist: Blacklist,
    private val channel: ReviewChannel,
    private val flags: ClaimFlags,
    private val dms: DirectMessages,
    private val productName: suspend (Long) -> String?,
    private val clock: Clock,
    private val operations: MemberOperations,
) {
    private val logger = LoggerFactory.getLogger(ReviewService::class.java)
    private val guard = VerificationGuard(blacklist)
    private val blacklist = blacklist

    suspend fun submit(
        userId: Long,
        marketplace: Marketplace,
        productId: Long,
        payment: PaymentRef?,
        noteRaw: String?,
        proof: Proof,
    ): SubmitResult {
        val operation = operations.enter(userId) ?: return SubmitResult.ErasureInProgress
        return operation.use { submitReview(userId, marketplace, productId, payment, noteRaw, proof) }
    }

    private suspend fun submitReview(
        userId: Long,
        marketplace: Marketplace,
        productId: Long,
        payment: PaymentRef?,
        noteRaw: String?,
        proof: Proof,
    ): SubmitResult {
        val name = productName(productId) ?: return SubmitResult.UnknownProduct
        if (channel.problems().isNotEmpty()) return SubmitResult.StaffUnreachable
        val blocked = if (payment != null) guard.check(userId, payment, productId) != VerificationVerdict.Allowed else blacklist.blocks(userId, productId)
        if (blocked) return SubmitResult.Blacklisted
        val note = noteRaw?.filterNot { Character.isISOControl(it) && it != '\n' }?.trim()?.takeIf { it.isNotEmpty() }?.let { LineCut.cut(it, MAX_NOTE) }

        val stored = audited.write(ACTOR, SUBMIT_REASON) { scope ->
            scope.tx.exec("LOCK TABLE erased_payments IN ROW SHARE MODE")
            payment?.let { links.lockPayment(scope, it) }
            val owner = payment?.let { links.claimantIn(scope, it) ?: store.approvedClaimant(scope, it) }
            if (payment != null && ErasedPaymentTable.contains(scope.tx, payment)) {
                scope.noChange()
                return@write SubmitResult.ClaimedByOther
            }
            if (owner != null) {
                scope.noChange()
                if (owner == userId) return@write SubmitResult.AlreadyYours
                val subject = scope.subject(userId)
                scope.afterCommit { flags.conflict(checkNotNull(payment), userId, owner, productId, subject) }
                return@write SubmitResult.ClaimedByOther
            }
            store.lockMember(scope, userId)
            if (store.countPending(scope, userId) >= MAX_PENDING) {
                scope.noChange()
                return@write SubmitResult.TooManyPending
            }
            val id = store.insert(scope, userId, marketplace, productId, payment?.reference, note, proof)
            if (id == null) {
                scope.noChange()
                return@write SubmitResult.AlreadyPending
            }
            scope.record(
                SUBMIT,
                userTarget(scope, userId),
                after = Snapshot(
                    mapOf(
                        "review" to id.toString(),
                        "marketplace" to marketplace.name,
                        "product" to productId.toString(),
                        "proof_type" to proof.type,
                        "proof_size" to proof.size.toString(),
                    ),
                ),
                affected = userId,
            )
            SubmitResult.Submitted(id)
        }
        if (stored !is SubmitResult.Submitted) return stored
        return deliver(ReviewCard(stored.reviewId, userId, marketplace, name, payment?.reference, note, proof), stored)
    }

    private suspend fun deliver(card: ReviewCard, submitted: SubmitResult.Submitted): SubmitResult {
        val messageId = try {
            channel.postReview(card)
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) { discard(card.reviewId) }
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not post review {} to staff", card.reviewId, failure)
            discard(card.reviewId)
            return SubmitResult.StaffUnreachable
        }
        try {
            audited.write(ACTOR, SUBMIT_REASON) { scope ->
                scope.noChange()
                store.attachMessage(scope, card.reviewId, messageId)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Review {} is posted as message {} but the message id was not stored", card.reviewId, messageId, failure)
        }
        return submitted
    }

    private suspend fun discard(reviewId: Long) {
        try {
            audited.write(ACTOR, DISCARD_REASON) { scope ->
                val review = store.lock(scope, reviewId)
                if (review == null || review.status != ReviewStatus.PENDING) {
                    scope.noChange()
                    return@write
                }
                store.decide(scope, reviewId, ReviewStatus.DISCARDED, null, null, clock.instant())
                scope.record(
                    DISCARD,
                    userTarget(scope, review.userId),
                    after = Snapshot(mapOf("review" to reviewId.toString())),
                    affected = review.userId,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Review {} could not be discarded after its post failed", reviewId, failure)
        }
    }

    /** [isStaff] is whether the clicker holds the staff permission; [duration] limits the license an approval gives, none meaning permanent. */
    suspend fun decide(staffId: Long, isStaff: Boolean, reviewId: Long, approve: Boolean, reason: Reason, duration: Duration?): DecideResult {
        if (!isStaff) return DecideResult.NotStaff
        val seen = store.find(reviewId) ?: return DecideResult.Missing
        if (seen.userId == staffId) return DecideResult.SelfDecision
        if (seen.status != ReviewStatus.PENDING) return DecideResult.AlreadyDecided
        val payment = seen.paymentRef?.let { PaymentRef(seen.marketplace, it) }
        if (approve) {
            val blocked = if (payment != null) guard.check(seen.userId, payment, seen.productId) != VerificationVerdict.Allowed else blacklist.blocks(seen.userId, seen.productId)
            if (blocked) return DecideResult.Blacklisted
        }
        val now = clock.instant()
        val expiresAt = duration?.let { now.plus(it) }

        val result = audited.write(Actor.Staff(staffId), reason) { scope ->
            val review = store.lock(scope, reviewId)
            if (review == null) {
                scope.noChange()
                return@write DecideResult.Missing
            }
            if (review.status != ReviewStatus.PENDING) {
                scope.noChange()
                return@write DecideResult.AlreadyDecided
            }
            if (!approve) {
                store.decide(scope, reviewId, ReviewStatus.DENIED, staffId, null, now)
                recordDecision(scope, DENY, review, null)
                return@write DecideResult.Denied
            }
            payment?.let { links.lockPayment(scope, it) }
            val owner = payment?.let { links.claimantIn(scope, it) ?: store.approvedClaimant(scope, it) }
            if ((owner != null && owner != review.userId) ||
                (payment != null && ErasedPaymentTable.contains(scope.tx, payment))
            ) {
                scope.noChange()
                return@write DecideResult.ClaimedByOther
            }
            val source = LicenseSource.valueOf(review.marketplace.name)
            val granted = licenseService.grantIn(scope, review.productId, review.userId, source, expiresAt)
            val outcome = when (granted) {
                is LicenseResult.Granted -> DecideResult.Approved(granted.license.id, alreadyHeld = false)
                LicenseResult.AlreadyGranting -> DecideResult.Approved(
                    licenseStore.lockOf(scope, review.userId, review.productId).lastOrNull { it.status == LicenseStatus.ACTIVE }?.id,
                    alreadyHeld = true,
                )
                LicenseResult.UnknownProduct -> {
                    scope.noChange()
                    return@write DecideResult.UnknownProduct
                }
                else -> error("Granting inside a review approval answered $granted")
            }
            store.decide(scope, reviewId, ReviewStatus.APPROVED, staffId, outcome.licenseId, now)
            recordDecision(scope, APPROVE, review, outcome.licenseId)
            outcome
        }
        if (result is DecideResult.Approved || result == DecideResult.Denied) afterDecision(seen, staffId, result, reason, expiresAt?.toString())
        return result
    }

    private suspend fun afterDecision(review: VerificationReview, staffId: Long, result: DecideResult, reason: Reason, until: String?) {
        val name = try {
            productName(review.productId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("Could not read the product name of review {}", review.id, failure)
            null
        } ?: "the product"
        val approved = result is DecideResult.Approved
        review.messageId?.let { messageId ->
            val text = if (approved) ReviewText.approved(staffId, until) else ReviewText.denied(staffId, reason.text)
            try {
                channel.markDecided(messageId, text)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("Review {} is decided but its message {} was not updated", review.id, messageId, failure)
            }
        }
        dms.send(review.userId, if (approved) ReviewText.dmApproved(name) else ReviewText.dmDenied(name, reason.text))
    }

    private fun recordDecision(scope: AuditScope, action: AuditAction, review: VerificationReview, licenseId: Long?) {
        scope.record(
            action,
            userTarget(scope, review.userId),
            after = Snapshot(
                mapOf(
                    "review" to review.id.toString(),
                    "marketplace" to review.marketplace.name,
                    "product" to review.productId.toString(),
                    "license" to licenseId?.toString(),
                ),
            ),
            affected = review.userId,
        )
    }

    private fun userTarget(scope: AuditScope, userId: Long) = AuditTarget(AuditTargetKind.USER, scope.subject(userId))

    companion object {
        const val MAX_PENDING = 3
        const val MAX_NOTE = 300

        private val ACTOR = Actor.System("verify")
        private val SUBMIT_REASON = checkNotNull(Reason.parse("verification review submitted"))
        private val DISCARD_REASON = checkNotNull(Reason.parse("verification review could not be delivered to staff"))
        private val SUBMIT = AuditAction("verify.review_submit")
        private val DISCARD = AuditAction("verify.review_discard")
        private val APPROVE = AuditAction("verify.review_approve")
        private val DENY = AuditAction("verify.review_deny")
    }
}
