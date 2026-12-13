package gg.aquatic.bot.marketplace

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import kotlinx.coroutines.runBlocking
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ListingRefsTest {
    private val now = OffsetDateTime.parse("2026-01-01T00:00:00Z")

    private fun listing(marketplace: Marketplace, url: String) = Listing(marketplace, url, 1000, ListingCurrency.USD)

    private fun product(id: Long, vararg listings: Listing) =
        Product(id, "p$id", "P$id", null, null, null, null, ProductStatus.ACTIVE, now, now, listings.toList())

    @Test
    fun `a BuiltByBit listing gives its resource id, a listing of another marketplace or without a resource is left out`() {
        val refs = ListingRefs {
            listOf(
                product(1, listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.4242/"), listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/x.9/")),
                product(2, listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/creators/someone.7/")),
                product(3, listing(Marketplace.BUILTBYBIT, "https://www.builtbybit.com/resources/77")),
            )
        }

        assertEquals(listOf(ListingRef(1, "4242"), ListingRef(3, "77")), runBlocking { refs.of(Marketplace.BUILTBYBIT) })
    }
}
