package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Marketplace

/** One marketplace's reviews. The feed reads a review missing from an answer as a removal, so an answer is complete or not [ProviderResult.Ok]. */
interface ReviewProvider {
    val marketplace: Marketplace

    /** Every review of [listing]; a page that could not be read or a list that is cut short is a failure, never a shorter list. */
    suspend fun reviews(listing: ListingRef): ProviderResult<List<MarketplaceReview>>

    /** The payment reference staff would have approved for [review]'s author on [listing], or null when the marketplace has no such mapping. */
    fun manualPayment(review: MarketplaceReview, listing: ListingRef): String? = null

    /**
     * The display name of [review]'s author, or Ok(null) when the marketplace has none to give; the archive stores a name only
     * from here and retries a failure on a later pass.
     */
    suspend fun authorName(review: MarketplaceReview): ProviderResult<String?> = ProviderResult.Ok(null)
}
