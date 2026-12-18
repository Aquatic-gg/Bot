package gg.aquatic.bot.reviews

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.reviews.store.ReviewStore
import java.time.Instant

/** The collection side of the store in memory: what the archive records, which refs staff suppressed, which authors are named. */
class InMemoryReviewStore : ReviewStore {
    val recorded = linkedMapOf<Pair<Marketplace, String>, ReviewRecord>()
    val authors = linkedMapOf<Pair<Marketplace, String>, String>()
    val suppressedRefs = mutableSetOf<String>()
    var failRecords = false

    override suspend fun record(marketplace: Marketplace, listing: ListingRef, reviews: List<ReviewRecord>): RecordOutcome {
        check(!failRecords) { "database down" }
        for (review in reviews) recorded[marketplace to review.reviewRef] = review
        return RecordOutcome(reviews.size, 0, 0, canary = false)
    }

    override suspend fun suppressed(marketplace: Marketplace, listing: ListingRef): Set<String> = suppressedRefs.toSet()

    override suspend fun namesMissing(marketplace: Marketplace, listing: ListingRef, limit: Int): List<String> =
        recorded.keys.filter { it.first == marketplace && it !in authors }.map { it.second }.take(limit)

    override suspend fun setAuthor(marketplace: Marketplace, reviewRef: String, author: String): Boolean =
        authors.putIfAbsent(marketplace to reviewRef, author) == null

    override suspend fun publicPage(productId: Long?, limit: Int, after: ReviewCursor?) = unused()

    override suspend fun aggregate(productId: Long?) = unused()

    override suspend fun aggregatesByProduct() = unused()

    override suspend fun adminPage(filter: ReviewFilter, limit: Int, after: ReviewCursor?) = unused()

    override suspend fun find(id: Long) = unused()

    override fun lock(scope: AuditScope, id: Long) = unused()

    override fun setState(scope: AuditScope, id: Long, state: ReviewState, subject: Long?, reason: String, at: Instant) = unused()

    override fun erase(scope: AuditScope, id: Long, subject: Long?, reason: String, at: Instant) = unused()

    override fun insertImported(scope: AuditScope, review: ImportedReview) = unused()

    override fun findByHash(scope: AuditScope, hash: String) = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not part of collection")
}
