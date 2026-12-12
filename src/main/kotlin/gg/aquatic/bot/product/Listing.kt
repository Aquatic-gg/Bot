package gg.aquatic.bot.product

/** Where and for how much a product is sold; the price is in minor units (cents) of [currency]. */
data class Listing(
    val marketplace: Marketplace,
    val url: String,
    val priceMinor: Int,
    val currency: ListingCurrency,
)
