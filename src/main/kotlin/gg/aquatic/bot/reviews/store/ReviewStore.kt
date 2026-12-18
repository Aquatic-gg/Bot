package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.RecordOutcome
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewProduct
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.ReviewState
import java.time.Instant

/**
 * The stored reviews. The public reads see only what the website may show: visible, with content, still listed, of an active
 * product. The writes that moderate or import take the [AuditScope] of their caller and commit with its audit entry.
 */
interface ReviewStore {
    /**
     * Stores one complete marketplace answer for [listing] in one transaction: new reviews are inserted, changed content,
     * badge, listing and product are updated, a delisted review that is listed again is relisted, and the stored reviews the
     * answer no longer lists are delisted. Moderation state is never touched and a deleted review is never refilled.
     * An answer that lists none of two or more stored reviews delists nothing ([RecordOutcome.canary]).
     */
    suspend fun record(marketplace: Marketplace, listing: ListingRef, reviews: List<ReviewRecord>): RecordOutcome

    /** The review refs of [listing] the feed must not post: hidden or deleted ones. */
    suspend fun suppressed(marketplace: Marketplace, listing: ListingRef): Set<String>

    /** Up to [limit] refs of [listing] that have content but no author name yet. */
    suspend fun namesMissing(marketplace: Marketplace, listing: ListingRef, limit: Int): List<String>

    /** Stores the author name of a review that has none; false when it already has one, is deleted or is unknown. */
    suspend fun setAuthor(marketplace: Marketplace, reviewRef: String, author: String): Boolean

    /** Public reviews, newest first; [productId] narrows to one product. At most [limit] rows after [after]. */
    suspend fun publicPage(productId: Long?, limit: Int, after: ReviewCursor?): ReviewPage

    /** The aggregate of exactly the reviews [publicPage] lists for the same [productId]. */
    suspend fun aggregate(productId: Long?): ReviewAggregate

    /** The aggregate of every active product that has a public review. */
    suspend fun aggregatesByProduct(): Map<ReviewProduct, ReviewAggregate>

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
