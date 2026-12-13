package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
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
    )
    private val bare = ProductView("bare", "Bare", ProductStatus.ACTIVE, emptyList(), null, null)

    @Test
    fun `the catalog has exactly the documented shape, ordered by slug and marketplace`() {
        val golden = """{"products":[""" +
            """{"slug":"aqua","name":"Aqua","versions":{"supported":"1.21-1.22","source":"spigot"},"listings":[""" +
            """{"marketplace":"builtbybit","url":"https://builtbybit.com/resources/1","price":{"amountMinor":1999,"currency":"USD"}},""" +
            """{"marketplace":"spigotmc","url":"https://www.spigotmc.org/resources/2","price":{"amountMinor":0,"currency":"EUR"}}]},""" +
            """{"slug":"bare","name":"Bare","versions":{"supported":null,"source":null},"listings":[]}]}"""

        assertEquals(golden, ProductJson.catalog(listOf(bare, aqua)).toString())
    }

    @Test
    fun `a single product is the same object as its catalog entry`() {
        val golden = """{"slug":"bare","name":"Bare","versions":{"supported":null,"source":null},"listings":[]}"""

        assertEquals(golden, ProductJson.product(bare).toString())
    }
}
