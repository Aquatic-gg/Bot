package gg.aquatic.bot.showcase

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import java.time.OffsetDateTime
import java.time.ZoneOffset

object ShowcaseFixtures {
    private val created = OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

    fun product(
        id: Long = 1,
        name: String = "Crates",
        status: ProductStatus = ProductStatus.ACTIVE,
        supportedVersions: String? = null,
        listings: List<Listing> = emptyList(),
        pingRoleId: Long? = null,
    ) = Product(
        id, name.lowercase().replace(' ', '-'), name, null, null, null, supportedVersions, status, created, created, listings,
        pingRoleId = pingRoleId,
    )

    fun listing(
        marketplace: Marketplace = Marketplace.SPIGOTMC,
        url: String = "https://www.spigotmc.org/resources/crates.1/",
        priceMinor: Int = 1500,
        currency: ListingCurrency = ListingCurrency.EUR,
    ) = Listing(marketplace, url, priceMinor, currency)
}
