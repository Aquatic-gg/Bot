package gg.aquatic.bot.reviewfeed

import java.time.Instant

/** One review as a marketplace lists it; [reviewerRef] is the marketplace's id of the author, [text] untrusted and possibly empty. */
data class MarketplaceReview(
    val reviewRef: String,
    val listingRef: String,
    val reviewerRef: String,
    val stars: Int,
    val text: String,
    val createdAt: Instant,
)
