package gg.aquatic.bot.product

/** A validated listing to set; only [ProductRules] builds one. */
@ConsistentCopyVisibility
data class ListingInput internal constructor(val listing: Listing)
