package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviewfeed.MarketplaceReview
import gg.aquatic.bot.reviewfeed.ReviewProvider
import java.time.Instant

/**
 * The reviews of a BuiltByBit resource. A row of another resource than the one asked is a failure, not a row to drop: a
 * silently shorter list would read as removals.
 *
 * NOT_VERIFIED (no token, no live call): the shape of the reviews endpoint and the type of `stars`; any deviation is read as
 * an unreadable answer.
 */
class BuiltByBitReviewProvider(private val client: BuiltByBitClient) : ReviewProvider {
    override val marketplace = Marketplace.BUILTBYBIT

    override suspend fun reviews(listing: ListingRef): ProviderResult<List<MarketplaceReview>> {
        val resource = listing.externalId.toLongOrNull()?.takeIf { it >= 1 } ?: return ProviderResult.Failed("invalid listing")
        val rows = when (val answer = client.reviews(resource)) {
            is ProviderResult.Ok -> answer.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(answer.wait)
            is ProviderResult.Failed -> return answer
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        if (rows.any { it.resourceId != resource }) return ProviderResult.Failed("malformed review", unreadable = true)
        return ProviderResult.Ok(
            rows.map {
                MarketplaceReview(
                    reviewRef = it.reviewId.toString(),
                    listingRef = listing.externalId,
                    reviewerRef = it.reviewerId.toString(),
                    stars = it.stars,
                    text = it.message,
                    createdAt = Instant.ofEpochSecond(it.createdAt),
                )
            },
        )
    }

    override suspend fun authorName(review: MarketplaceReview): ProviderResult<String?> {
        val reviewer = review.reviewerRef.toLongOrNull()?.takeIf { it >= 1 } ?: return ProviderResult.Ok(null)
        return client.memberName(reviewer)
    }

    override fun manualPayment(review: MarketplaceReview, listing: ListingRef): String? {
        val resource = listing.externalId.toLongOrNull()?.takeIf { it >= 1 } ?: return null
        val reviewer = review.reviewerRef.toLongOrNull()?.takeIf { it >= 1 } ?: return null
        return BuiltByBitLicense.paymentOf(resource, reviewer).reference
    }
}
