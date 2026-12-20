package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ListingRefs
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.channel.ReviewFeedChannel
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * One pass asks every active product's marketplace listing for its complete list of reviews and mirrors them into the feed
 * channel. An answer that is not complete changes nothing for that listing, a rate limit ends the pass, and a channel with
 * problems pauses the pass before the marketplace is asked at all.
 */
class ReviewFeedService(
    private val providers: List<ReviewProvider>,
    private val products: suspend () -> List<Product>,
    private val badges: BuyerBadgeSource,
    private val feed: Feed,
) {
    /** The Discord side of the pass. */
    class Feed(val channel: ReviewFeedChannel, val planner: ReviewFeedPlanner, val writer: FeedWriter)

    private val logger = LoggerFactory.getLogger(ReviewFeedService::class.java)
    private val listings = ListingRefs(::activeProducts)
    private var reportedProblems: List<String> = emptyList()
    private val sharedReported = HashSet<Pair<Marketplace, String>>()

    suspend fun pass() {
        if (!channelUsable()) return
        val byId = activeProducts().associateBy { it.id }
        val writes = mutableListOf<FeedWrite>()
        collect@ for (provider in providers) {
            for (listing in resources(provider)) {
                val product = byId[listing.productId] ?: continue
                when (val answer = provider.reviews(listing)) {
                    is ProviderResult.Ok -> {
                        val planned = try {
                            val reviews = answer.value.distinctBy { it.reviewRef }
                            val manual = reviews.mapNotNull { review -> provider.manualPayment(review, listing)?.let { review.reviewerRef to it } }.toMap()
                            val badged = badges.verified(provider.marketplace, listing, reviews.map { it.reviewerRef }.distinct(), manual)
                            feed.planner.plan(provider, listing, product, answer.value, badged, feed.channel.channelId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.error("Reviews of {} listing {} could not be planned", provider.marketplace, listing.externalId, e)
                            continue
                        }
                        writes += planned
                    }
                    is ProviderResult.RateLimited -> {
                        logger.info("{} asked the review feed to wait; the pass ends here", provider.marketplace)
                        break@collect
                    }
                    is ProviderResult.Failed -> logger.warn("Reviews of {} listing {} could not be read: {}", provider.marketplace, listing.externalId, answer.reason)
                    ProviderResult.InvalidClaim -> logger.warn("Reviews of {} listing {} were refused", provider.marketplace, listing.externalId)
                }
            }
        }
        feed.writer.apply(writes)
    }

    private suspend fun channelUsable(): Boolean {
        val problems = feed.channel.problems()
        if (problems.isNotEmpty()) {
            if (problems != reportedProblems) logger.warn("Review feed is paused: {}", problems.joinToString("; "))
            reportedProblems = problems
            return false
        }
        reportedProblems = emptyList()
        return true
    }

    /**
     * One entry per marketplace resource, the lowest product id first. Two products on one resource would otherwise plan the
     * same reviews twice, flip their titles and count every miss twice.
     */
    private suspend fun resources(provider: ReviewProvider): List<ListingRef> {
        val unique = LinkedHashMap<String, ListingRef>()
        for (listing in listings.of(provider.marketplace).sortedBy { it.productId }) {
            val kept = unique.putIfAbsent(listing.externalId, listing) ?: continue
            if (kept.productId != listing.productId && sharedReported.size < MAX_REPORTED && sharedReported.add(provider.marketplace to listing.externalId)) {
                logger.warn("Products {} and {} share {} resource {}; its reviews are mirrored for product {} only", kept.productId, listing.productId, provider.marketplace, listing.externalId, kept.productId)
            }
        }
        return unique.values.toList()
    }

    private companion object {
        const val MAX_REPORTED = 1000
    }

    private suspend fun activeProducts(): List<Product> = products().filter { it.status == ProductStatus.ACTIVE }
}
