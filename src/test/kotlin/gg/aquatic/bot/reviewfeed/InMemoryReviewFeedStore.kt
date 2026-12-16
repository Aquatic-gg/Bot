package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviewfeed.store.FeedEntry
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.reviewfeed.store.ReviewFeedStore
import java.time.Clock
import java.time.OffsetDateTime

/** The store contract in memory, with the same guards as the table (claim, expected states). */
class InMemoryReviewFeedStore(private val clock: Clock = Clock.systemUTC()) : ReviewFeedStore {
    private val now get() = OffsetDateTime.now(clock)
    val rows = linkedMapOf<Pair<Marketplace, String>, FeedEntry>()
    private val seeded = mutableSetOf<Pair<Marketplace, String>>()

    fun row(ref: String): FeedEntry = rows.values.single { it.reviewRef == ref }

    private fun change(marketplace: Marketplace, ref: String, block: (FeedEntry) -> FeedEntry) {
        val key = marketplace to ref
        rows[key]?.let { rows[key] = block(it) }
    }

    override suspend fun entriesOf(marketplace: Marketplace, listing: ListingRef) =
        rows.values.filter { it.marketplace == marketplace && it.listingRef == listing.externalId }

    override suspend fun isSeeded(marketplace: Marketplace, listing: ListingRef) = (marketplace to listing.externalId) in seeded

    override suspend fun seed(marketplace: Marketplace, listing: ListingRef, reviewRefs: Collection<String>) {
        seeded += marketplace to listing.externalId
        for (ref in reviewRefs) {
            rows.putIfAbsent(marketplace to ref, entry(marketplace, listing, ref, FeedState.SEEDED))
        }
    }

    override suspend fun claim(marketplace: Marketplace, listing: ListingRef, reviewRef: String): Boolean {
        val key = marketplace to reviewRef
        val existing = rows[key]
        if (existing != null && existing.state != FeedState.REMOVED) return false
        rows[key] = entry(marketplace, listing, reviewRef, FeedState.PENDING)
        return true
    }

    override suspend fun retryFailed(entry: FeedEntry): Boolean {
        val key = entry.marketplace to entry.reviewRef
        if (entry.state != FeedState.FAILED || rows[key] != entry) return false
        rows[key] = entry.copy(state = FeedState.PENDING, attempts = 0, misses = 0, updatedAt = now)
        return true
    }

    override suspend fun markPosted(marketplace: Marketplace, reviewRef: String, channelId: Long, messageId: Long, contentHash: String): Boolean {
        val row = rows[marketplace to reviewRef] ?: return false
        if (row.state != FeedState.PENDING) return false
        rows[marketplace to reviewRef] = row.copy(state = FeedState.POSTED, channelId = channelId, messageId = messageId, contentHash = contentHash, attempts = 0, misses = 0)
        return true
    }

    override suspend fun markEdited(marketplace: Marketplace, reviewRef: String, contentHash: String) =
        change(marketplace, reviewRef) { if (it.state == FeedState.POSTED) it.copy(contentHash = contentHash) else it }

    override suspend fun setState(marketplace: Marketplace, reviewRef: String, from: Set<FeedState>, to: FeedState): Boolean {
        val row = rows[marketplace to reviewRef] ?: return false
        if (row.state !in from) return false
        rows[marketplace to reviewRef] = row.copy(state = to, updatedAt = now)
        return true
    }

    override suspend fun recordMiss(marketplace: Marketplace, reviewRef: String): Int {
        change(marketplace, reviewRef) { it.copy(misses = it.misses + 1) }
        return rows[marketplace to reviewRef]?.misses ?: 0
    }

    override suspend fun clearMisses(marketplace: Marketplace, reviewRef: String) = change(marketplace, reviewRef) { it.copy(misses = 0) }

    override suspend fun recordFailure(marketplace: Marketplace, reviewRef: String): Int {
        change(marketplace, reviewRef) { it.copy(attempts = it.attempts + 1) }
        return rows[marketplace to reviewRef]?.attempts ?: 0
    }

    private fun entry(marketplace: Marketplace, listing: ListingRef, ref: String, state: FeedState) =
        FeedEntry(marketplace, ref, listing.externalId, listing.productId, state, null, null, null, 0, 0, now)
}
