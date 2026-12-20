package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewState
import java.time.Instant

/**
 * The staff-entered reviews. The public reads see only what the website may show: visible and with content. The writes that
 * moderate or import take the [AuditScope] of their caller and commit with its audit entry.
 */
interface ReviewStore {
    /** Public reviews, newest first: at most [limit] rows after [after]. */
    suspend fun publicPage(limit: Int, after: ReviewCursor?): ReviewPage

    /** The aggregate of exactly the reviews [publicPage] lists. */
    suspend fun aggregate(): ReviewAggregate

    /** Staff view of every state, newest first. */
    suspend fun adminPage(filter: ReviewFilter, limit: Int, after: ReviewCursor?): ReviewPage

    /** The review [id] in any state, or null. */
    suspend fun find(id: Long): Review?

    /** The review [id] locked until the caller's transaction ends, or null. */
    fun lock(scope: AuditScope, id: Long): Review?

    /** Sets [state] and the moderation stamp of the review [id]; [subject] is the actor's audit subject. */
    fun setState(scope: AuditScope, id: Long, state: ReviewState, subject: Long?, reason: String, at: Instant)

    /** Turns the review [id] into its tombstone: DELETED, content cleared, moderation stamped. */
    fun erase(scope: AuditScope, id: Long, subject: Long?, reason: String, at: Instant)

    /** Stores an upload; the new id, or null when a review with the same hash exists (deleted ones included). */
    fun insertImported(scope: AuditScope, review: ImportedReview): Long?

    /** The imported review with [hash], or null. */
    fun findByHash(scope: AuditScope, hash: String): Review?
}
