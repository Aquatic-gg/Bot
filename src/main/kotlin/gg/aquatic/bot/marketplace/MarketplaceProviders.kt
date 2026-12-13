package gg.aquatic.bot.marketplace

import gg.aquatic.bot.product.Marketplace

/** The providers that are configured, by marketplace; a marketplace without one cannot verify. */
class MarketplaceProviders(providers: Collection<MarketplaceProvider>) {
    private val byMarketplace: Map<Marketplace, MarketplaceProvider> = providers.associateBy { it.marketplace }

    init {
        require(byMarketplace.size == providers.size) { "Two providers answer for one marketplace" }
    }

    val marketplaces: Set<Marketplace> get() = byMarketplace.keys

    operator fun get(marketplace: Marketplace): MarketplaceProvider? = byMarketplace[marketplace]
}
