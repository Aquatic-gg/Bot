package gg.aquatic.bot.product

/** The public read model: no Discord ids, no staff, no internal timestamps (only the marketplace versions' own), so nothing internal can leak through it. */
data class ProductView(
    val slug: String,
    val name: String,
    val status: ProductStatus,
    val listings: List<Listing>,
    val versionSource: String?,
    val supportedVersions: String?,
    val marketplaceVersions: List<MarketplaceVersionView> = emptyList(),
)
