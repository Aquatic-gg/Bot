package gg.aquatic.bot.marketplace

/** A product's listing on one marketplace: the marketplace's own id of it, as parsed from the listing URL. */
data class ListingRef(val productId: Long, val externalId: String)
