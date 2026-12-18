package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.MarketplaceVersionView
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class ProductJsonContractTest {
    private val aqua = ProductView(
        slug = "aqua",
        name = "Aqua",
        status = ProductStatus.ACTIVE,
        listings = listOf(
            Listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/2", 0, ListingCurrency.EUR),
            Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/1", 1999, ListingCurrency.USD),
        ),
        versionSource = "spigot",
        supportedVersions = "1.21-1.22",
        marketplaceVersions = listOf(
            MarketplaceVersionView(
                Marketplace.POLYMART, "1.0", null, "https://polymart.org/resource/x.7",
                Instant.parse("2026-12-10T09:00:00Z"), true,
            ),
            MarketplaceVersionView(
                Marketplace.BUILTBYBIT, "2.1.0", Instant.parse("2026-12-01T10:00:00Z"), "https://builtbybit.com/resources/1",
                Instant.parse("2026-12-18T09:00:00Z"), false,
            ),
        ),
    )
    private val bare = ProductView("bare", "Bare", ProductStatus.ACTIVE, emptyList(), null, null)

    @Test
    fun `the catalog has exactly the documented shape, ordered by slug and marketplace`() {
        val golden = """{"products":[""" +
            """{"slug":"aqua","name":"Aqua","versions":{"supported":"1.21-1.22","source":"spigot"},"listings":[""" +
            """{"marketplace":"builtbybit","url":"https://builtbybit.com/resources/1","price":{"amountMinor":1999,"currency":"USD"}},""" +
            """{"marketplace":"spigotmc","url":"https://www.spigotmc.org/resources/2","price":{"amountMinor":0,"currency":"EUR"}}],""" +
            """"marketplaceVersions":[""" +
            """{"marketplace":"builtbybit","version":"2.1.0","releasedAt":"2026-12-01T10:00:00Z","url":"https://builtbybit.com/resources/1",""" +
            """"checkedAt":"2026-12-18T09:00:00Z","stale":false},""" +
            """{"marketplace":"polymart","version":"1.0","releasedAt":null,"url":"https://polymart.org/resource/x.7",""" +
            """"checkedAt":"2026-12-10T09:00:00Z","stale":true}]},""" +
            """{"slug":"bare","name":"Bare","versions":{"supported":null,"source":null},"listings":[],"marketplaceVersions":[]}]}"""

        assertEquals(golden, ProductJson.catalog(listOf(bare, aqua)).toString())
    }

    @Test
    fun `a single product is the same object as its catalog entry`() {
        val golden = """{"slug":"bare","name":"Bare","versions":{"supported":null,"source":null},"listings":[],"marketplaceVersions":[]}"""

        assertEquals(golden, ProductJson.product(bare).toString())
    }
}
