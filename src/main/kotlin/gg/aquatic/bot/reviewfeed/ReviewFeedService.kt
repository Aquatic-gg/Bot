package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ListingRefs
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.channel.ReviewFeedChannel
import org.slf4j.LoggerFactory

/**
 * One pass mirrors the marketplaces' reviews of the active products into the feed channel. Every listing is asked for its
 * complete list of reviews; an answer that is not complete changes nothing for that listing, a rate limit ends the pass.
 */
class ReviewFeedService(
    private val providers: List<ReviewProvider>,
    private val products: suspend () -> List<Product>,
    private val channel: ReviewFeedChannel,
    private val planner: ReviewFeedPlanner,
    private val writer: FeedWriter,
) {
    private val logger = LoggerFactory.getLogger(ReviewFeedService::class.java)
    private val listings = ListingRefs(::activeProducts)
    private var reportedProblems: List<String> = emptyList()
    private val sharedReported = HashSet<Pair<Marketplace, String>>()

    suspend fun pass() {
        val problems = channel.problems()
        if (problems.isNotEmpty()) {
            if (problems != reportedProblems) logger.warn("Review feed is paused: {}", problems.joinToString("; "))
            reportedProblems = problems
            return
        }
        reportedProblems = emptyList()

        val byId = activeProducts().associateBy { it.id }
        val writes = mutableListOf<FeedWrite>()
        collect@ for (provider in providers) {
            for (listing in resources(provider)) {
                val product = byId[listing.productId] ?: continue
                when (val answer = provider.reviews(listing)) {
                    is ProviderResult.Ok -> writes += planner.plan(provider, listing, product, answer.value, channel.channelId)
                    is ProviderResult.RateLimited -> {
                        logger.info("{} asked the review feed to wait; the pass ends here", provider.marketplace)
                        break@collect
                    }
                    is ProviderResult.Failed -> logger.warn("Reviews of {} listing {} could not be read: {}", provider.marketplace, listing.externalId, answer.reason)
                    ProviderResult.InvalidClaim -> logger.warn("Reviews of {} listing {} were refused", provider.marketplace, listing.externalId)
                }
            }
        }
        writer.apply(writes)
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
