package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient

/**
 * Reads the reviews of a BuiltByBit resource and keeps only whether one was written by a given buyer; the text and the stars
 * are dropped as soon as they are read. A review's `reviewer_id` is taken to be the buyer id of the license
 * (`marketplace_purchases.buyer_ref`), as [gg.aquatic.bot.reviewfeed.BuyerBadges] already assumes.
 *
 * NOT_VERIFIED: the live shape of the BuiltByBit reviews answer and that `reviewer_id` equals the license buyer id were not
 * checked against the live API.
 */
class BuiltByBitReviewLookup(private val client: BuiltByBitClient) : ReviewLookup {
    override suspend fun hasReview(resourceId: Long, buyerRefs: Set<String>): ProviderResult<Boolean> {
        if (buyerRefs.isEmpty()) return ProviderResult.Failed("no buyer to look for")
        return when (val result = client.reviews(resourceId)) {
            is ProviderResult.Ok -> ProviderResult.Ok(result.value.any { it.reviewerId.toString() in buyerRefs })
            is ProviderResult.RateLimited -> result
            is ProviderResult.Failed -> result
            ProviderResult.InvalidClaim -> ProviderResult.InvalidClaim
        }
    }
}
