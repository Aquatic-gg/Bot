package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.reviewfeed.store.FeedEntry
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.reviewfeed.store.ReviewFeedStore
import gg.aquatic.bot.reviews.ArchivedListing
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * Compares one complete answer about a listing with what the feed stored and decides the writes. It changes the store only
 * for bookkeeping that cannot be repeated by mistake (seeding, claiming, misses); the channel is touched by the [FeedWriter].
 */
class ReviewFeedPlanner(
    private val store: ReviewFeedStore,
    private val renderer: ReviewFeedRenderer = ReviewFeedRenderer(),
    private val clock: Clock = Clock.systemUTC(),
) {
    private val logger = LoggerFactory.getLogger(ReviewFeedPlanner::class.java)

    /**
     * [channelId] is the feed channel now configured: a message in any other channel is left as it is, never edited or deleted.
     * A review in [archived]'s suppressed set is never claimed or posted, and its posted message is deleted; once staff restore
     * it, it is claimed and posted again like a returned review.
     */
    suspend fun plan(
        provider: ReviewProvider,
        listing: ListingRef,
        product: Product,
        answer: List<MarketplaceReview>,
        archived: ArchivedListing,
        channelId: Long,
    ): List<FeedWrite> {
        val marketplace = provider.marketplace
        val reviews = answer.distinctBy { it.reviewRef }
        if (!store.isSeeded(marketplace, listing)) {
            store.seed(marketplace, listing, reviews.map { it.reviewRef })
            return emptyList()
        }
        val entries = store.entriesOf(marketplace, listing).associateBy { it.reviewRef }
        val listed = reviews.mapTo(HashSet()) { it.reviewRef }
        val writes = mutableListOf<FeedWrite>()
        val suppressed = archived.suppressed
        for (entry in entries.values) {
            if (entry.reviewRef !in suppressed) continue
            val messageId = entry.messageId
            val posted = entry.state == FeedState.POSTED && messageId != null && entry.channelId == channelId
            if (posted || entry.state == FeedState.PENDING) {
                writes += FeedWrite.Delete(marketplace, entry.reviewRef, messageId.takeIf { posted }, ReviewFeedCard.footer(marketplace, entry.reviewRef), entry.state)
            }
        }
        planMisses(provider, listing, entries.values, listed, suppressed, channelId, writes)

        val url = product.listings.filter { it.marketplace == marketplace }.singleOrNull()?.url
        val retryBefore = clock.instant().minus(FAILURE_DELAY)
        for (review in reviews) {
            if (review.reviewRef in suppressed) continue
            val entry = entries[review.reviewRef]
            if (entry != null && entry.misses > 0) store.clearMisses(marketplace, review.reviewRef)
            fun card() = renderer.render(review, marketplace, product.name, url, review.reviewerRef in archived.badged)
            when (entry?.state) {
                null, FeedState.REMOVED ->
                    if (store.claim(marketplace, listing, review.reviewRef)) {
                        writes += FeedWrite.Post(marketplace, review.reviewRef, card(), review.createdAt, recovering = false)
                    }
                FeedState.PENDING -> writes += FeedWrite.Post(marketplace, review.reviewRef, card(), review.createdAt, recovering = true)
                FeedState.POSTED -> {
                    val shown = card()
                    val messageId = entry.messageId
                    if (messageId != null && entry.channelId == channelId && shown.hash != entry.contentHash) {
                        writes += FeedWrite.Edit(marketplace, review.reviewRef, messageId, shown)
                    }
                }
                FeedState.FAILED ->
                    if (!entry.updatedAt.toInstant().isAfter(retryBefore) && store.retryFailed(entry)) {
                        writes += FeedWrite.Post(marketplace, review.reviewRef, card(), review.createdAt, recovering = true)
                    }
                FeedState.SEEDED, FeedState.HIDDEN -> Unit
            }
        }
        return writes
    }

    /**
     * A SEEDED row only feeds the canary: it was never posted, so its absence changes nothing, and counting its misses
     * would let a later sighting of it look like a removed review that came back.
     */
    private suspend fun planMisses(
        provider: ReviewProvider,
        listing: ListingRef,
        entries: Collection<FeedEntry>,
        listed: Set<String>,
        suppressed: Set<String>,
        channelId: Long,
        writes: MutableList<FeedWrite>,
    ) {
        val marketplace = provider.marketplace
        val live = entries.filter { it.state in LIVE }
        val absent = live.filter { it.reviewRef !in listed }
        if (live.size >= MIN_FOR_CANARY && absent.size == live.size) {
            logger.error("{} listed none of the {} reviews the feed holds for listing {}; nothing is removed, check the token and the account", marketplace, live.size, listing.externalId)
            return
        }
        for (entry in absent) {
            if (entry.state == FeedState.SEEDED || entry.reviewRef in suppressed) continue
            if (store.recordMiss(marketplace, entry.reviewRef) < MISSES_TO_REMOVE) continue
            val messageId = entry.messageId
            val ours = entry.state == FeedState.PENDING || (entry.state == FeedState.POSTED && messageId != null && entry.channelId == channelId)
            if (ours) {
                writes += FeedWrite.Delete(marketplace, entry.reviewRef, messageId, ReviewFeedCard.footer(marketplace, entry.reviewRef), entry.state)
            } else {
                store.setState(marketplace, entry.reviewRef, MISSED, FeedState.REMOVED)
            }
        }
    }

    private companion object {
        const val MISSES_TO_REMOVE = 2
        const val MIN_FOR_CANARY = 2
        val FAILURE_DELAY: Duration = Duration.ofHours(24)

        /** HIDDEN is left out: a review staff took down must stay hidden even if the marketplace drops and restores it. */
        val MISSED = setOf(FeedState.PENDING, FeedState.POSTED)
        val LIVE = MISSED + FeedState.SEEDED
    }
}
