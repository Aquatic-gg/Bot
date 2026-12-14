package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace

class FakeReviewProvider : ReviewProvider {
    override val marketplace = Marketplace.BUILTBYBIT
    var answer: ProviderResult<List<MarketplaceReview>> = ProviderResult.Ok(emptyList())
    var asked = 0

    override suspend fun reviews(listing: ListingRef): ProviderResult<List<MarketplaceReview>> {
        asked++
        return answer
    }

    override fun manualPayment(review: MarketplaceReview, listing: ListingRef) = "${listing.externalId}-${review.reviewerRef}"
}
