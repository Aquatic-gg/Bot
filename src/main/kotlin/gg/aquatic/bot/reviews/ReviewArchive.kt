package gg.aquatic.bot.reviews

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.reviews.store.ReviewStore
import gg.aquatic.bot.reviewfeed.BuyerBadgeSource
import gg.aquatic.bot.reviewfeed.MarketplaceReview
import gg.aquatic.bot.reviewfeed.ReviewProvider
import org.slf4j.LoggerFactory

/**
 * Stores every complete marketplace answer in the review store, whether or not a Discord feed exists. The buyer badge is
 * judged here from the reviewer's marketplace id, which is used and dropped; the store never sees it.
 */
class ReviewArchive(
    private val store: ReviewStore,
    private val badges: BuyerBadgeSource,
) {
    private val logger = LoggerFactory.getLogger(ReviewArchive::class.java)
    private val unresolved = HashSet<Pair<Marketplace, String>>()

    /** The author-name lookups one pass may still make; a rate limit ends them for the rest of the pass. */
    class Lookups internal constructor(internal var remaining: Int = MAX_LOOKUPS_PER_PASS, internal var stopped: Boolean = false)

    fun lookups() = Lookups()

    suspend fun archive(
        provider: ReviewProvider,
        listing: ListingRef,
        product: Product,
        answer: List<MarketplaceReview>,
        lookups: Lookups,
    ): ArchivedListing {
        val marketplace = provider.marketplace
        val reviews = answer.distinctBy { it.reviewRef }
        val manual = reviews.mapNotNull { review -> provider.manualPayment(review, listing)?.let { review.reviewerRef to it } }.toMap()
        val badged = badges.verified(marketplace, listing, reviews.map { it.reviewerRef }.distinct(), manual)
        val url = product.listings.filter { it.marketplace == marketplace }.singleOrNull()?.url?.takeIf { it.startsWith("https://") && it.length <= MAX_URL }
        val records = reviews.map {
            ReviewRecord(it.reviewRef, it.stars, ReviewText.clean(it.text), it.createdAt, it.reviewerRef in badged, url)
        }
        val outcome = store.record(marketplace, listing, records)
        if (outcome.canary) {
            logger.error("{} listed none of the reviews stored for listing {}; nothing is delisted, check the token and the account", marketplace, listing.externalId)
        }
        fillNames(provider, listing, reviews, lookups)
        return ArchivedListing(badged, store.suppressed(marketplace, listing))
    }

    private suspend fun fillNames(provider: ReviewProvider, listing: ListingRef, reviews: List<MarketplaceReview>, lookups: Lookups) {
        if (lookups.stopped || lookups.remaining <= 0) return
        val marketplace = provider.marketplace
        val byRef = reviews.associateBy { it.reviewRef }
        for (ref in store.namesMissing(marketplace, listing, CANDIDATES)) {
            if (lookups.stopped || lookups.remaining <= 0) return
            val review = byRef[ref] ?: continue
            val key = marketplace to ref
            if (key in unresolved) continue
            lookups.remaining--
            when (val answer = provider.authorName(review)) {
                is ProviderResult.Ok -> {
                    val name = answer.value?.let(ReviewText::author)
                    if (name == null) remember(key) else store.setAuthor(marketplace, ref, name)
                }
                is ProviderResult.RateLimited -> {
                    lookups.stopped = true
                    logger.info("{} asked author lookups to wait; they end for this pass", marketplace)
                }
                is ProviderResult.Failed -> logger.warn("The author of {} review {} could not be read: {}", marketplace, ref, answer.reason)
                ProviderResult.InvalidClaim -> logger.warn("The author of {} review {} was refused", marketplace, ref)
            }
        }
    }

    /** A review whose author the marketplace cannot name is not asked again until the next start; the set is bounded. */
    private fun remember(key: Pair<Marketplace, String>) {
        if (unresolved.size >= MAX_UNRESOLVED) unresolved.clear()
        unresolved.add(key)
    }

    companion object {
        const val MAX_LOOKUPS_PER_PASS = 10
        private const val CANDIDATES = 50
        private const val MAX_UNRESOLVED = 10_000
        private const val MAX_URL = 512
    }
}
