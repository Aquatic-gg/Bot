package gg.aquatic.bot.product

/** Where the catalog gets the marketplace versions to show; the product package depends on this, never on the one reading them. */
fun interface MarketplaceVersionSource {
    /** The versions to show, by product id. */
    suspend fun of(products: List<Product>): Map<Long, List<MarketplaceVersionView>>
}
