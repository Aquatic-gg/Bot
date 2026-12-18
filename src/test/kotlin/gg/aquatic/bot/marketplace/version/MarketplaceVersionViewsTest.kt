package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarketplaceVersionViewsTest {
    private val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")
    private val clock = MutableClock()
    private val records = MemoryVersionRecords()
    private val views = MarketplaceVersionViews(records, Duration.ofMinutes(45), clock)

    private val listing = Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/5", 1000, ListingCurrency.USD)
    private val product = Product(1, "p1", "P1", null, null, null, null, ProductStatus.ACTIVE, stamp, stamp, listOf(listing))

    private suspend fun store(resource: String) {
        records.record(1, Marketplace.BUILTBYBIT, resource, VersionRead.Found("2.0", null), clock.instant())
    }

    @Test
    fun `a version is stale after three missed polls`() {
        assertEquals(Duration.ofMinutes(45), MarketplaceVersionViews.staleAfter(15))
    }

    @Test
    fun `a stored version shows with the listing page address and turns stale after the configured age`() = runBlocking {
        store("5")
        val fresh = views.of(listOf(product)).getValue(1).single()
        clock.advance(Duration.ofMinutes(46))
        val old = views.of(listOf(product)).getValue(1).single()

        assertEquals("https://builtbybit.com/resources/5", fresh.url)
        assertEquals(false, fresh.stale)
        assertEquals(true, old.stale)
        assertEquals("2.0", old.version)
    }

    @Test
    fun `a value read for another resource than the listing names now is not shown`() = runBlocking {
        store("6")

        assertTrue(views.of(listOf(product)).getValue(1).isEmpty())
    }

    @Test
    fun `a listing with nothing read yet has no entry`() = runBlocking {
        assertTrue(views.of(listOf(product)).getValue(1).isEmpty())
    }

    @Test
    fun `a store that fails gives no versions instead of failing`() = runBlocking {
        store("5")
        records.failing = true

        assertTrue(views.of(listOf(product)).isEmpty())
    }
}
