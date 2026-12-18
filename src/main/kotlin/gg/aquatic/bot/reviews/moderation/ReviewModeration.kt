package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.store.ReviewStore
import java.time.Clock

/** Staff moderation of stored reviews; every change commits with its audit entry. */
class ReviewModeration(
    private val audited: AuditedTransactions,
    private val store: ReviewStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun hide(actor: Actor.Staff, reason: Reason, id: Long): ReviewModerationResult =
        switch(actor, reason, id, ReviewState.HIDDEN, HIDE)

    suspend fun restore(actor: Actor.Staff, reason: Reason, id: Long): ReviewModerationResult =
        switch(actor, reason, id, ReviewState.VISIBLE, RESTORE)

    /** Deletes a hidden or imported review for good; the audit entry keeps what it said. */
    suspend fun delete(actor: Actor.Staff, reason: Reason, id: Long): ReviewModerationResult {
        val outcome = audited.write(actor, reason) { scope ->
            val review = store.lock(scope, id)
            when {
                review == null -> scope.noChange().let { ReviewModerationResult.NotFound }
                review.state == ReviewState.DELETED -> scope.noChange().let { ReviewModerationResult.AlreadyDeleted }
                review.state == ReviewState.VISIBLE && review.origin == ReviewOrigin.MARKETPLACE ->
                    scope.noChange().let { ReviewModerationResult.StillVisible }
                else -> {
                    store.erase(scope, id, scope.subject(actor.discordUserId), reason.text, clock.instant())
                    scope.record(DELETE, target(id), copyOf(review), Snapshot(mapOf("state" to ReviewState.DELETED.name)))
                    ReviewModerationResult.Changed(review)
                }
            }
        }
        return if (outcome is ReviewModerationResult.Changed) outcome.copy(review = checkNotNull(store.find(id))) else outcome
    }

    private suspend fun switch(
        actor: Actor.Staff,
        reason: Reason,
        id: Long,
        to: ReviewState,
        action: AuditAction,
    ): ReviewModerationResult {
        val outcome = audited.write(actor, reason) { scope ->
            val review = store.lock(scope, id)
            when {
                review == null -> scope.noChange().let { ReviewModerationResult.NotFound }
                review.state == ReviewState.DELETED -> scope.noChange().let { ReviewModerationResult.AlreadyDeleted }
                review.state == to -> scope.noChange().let { ReviewModerationResult.Unchanged(review) }
                else -> {
                    store.setState(scope, id, to, scope.subject(actor.discordUserId), reason.text, clock.instant())
                    scope.record(
                        action,
                        target(id),
                        Snapshot(mapOf("state" to review.state.name)),
                        Snapshot(mapOf("state" to to.name)),
                    )
                    ReviewModerationResult.Changed(review)
                }
            }
        }
        return if (outcome is ReviewModerationResult.Changed) outcome.copy(review = checkNotNull(store.find(id))) else outcome
    }

    private fun target(id: Long) = AuditTarget(AuditTargetKind.REVIEW, id)

    /** Everything the review said, so the entry can answer what was deleted; no buyer id exists to leave out. */
    private fun copyOf(review: Review) = Snapshot(
        mapOf(
            "origin" to review.origin.name,
            "marketplace" to review.marketplace?.name,
            "reviewRef" to review.reviewRef,
            "product" to review.product?.slug,
            "rating" to review.rating?.toString(),
            "author" to review.author,
            "text" to review.text,
            "date" to review.reviewedAt?.toString(),
            "sourceUrl" to review.sourceUrl,
            "state" to review.state.name,
        ),
    )

    private companion object {
        val HIDE = AuditAction("review.hide")
        val RESTORE = AuditAction("review.restore")
        val DELETE = AuditAction("review.delete")
    }
}
