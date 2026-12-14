package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace

/** Tells which review authors are buyers of a listing's product. */
fun interface BuyerBadgeSource {
    /**
     * The members of [reviewerRefs] who hold the verified-buyer badge for [listing]. [manualPayments] maps a reviewer to the
     * payment reference a staff-approved proof of that reviewer would carry; a reviewer without an entry cannot be matched to one.
     */
    suspend fun verified(
        marketplace: Marketplace,
        listing: ListingRef,
        reviewerRefs: Collection<String>,
        manualPayments: Map<String, String>,
    ): Set<String>
}
