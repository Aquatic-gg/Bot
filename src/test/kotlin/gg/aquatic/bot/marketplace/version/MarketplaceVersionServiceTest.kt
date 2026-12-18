package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class MarketplaceVersionServiceTest {
    private val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")
    private val clock = MutableClock()
    private val records = MemoryVersionRecords()
    private var changes = 0

    private fun bbb(id: Int) = Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/$id", 1000, ListingCurrency.USD)

    private fun voxel(id: Int) = Listing(Marketplace.POLYMART, "https://polymart.org/resource/x.$id", 1000, ListingCurrency.USD)

    private fun product(id: Long, vararg listings: Listing, status: ProductStatus = ProductStatus.ACTIVE) =
        Product(id, "p$id", "P$id", null, null, null, null, status, stamp, stamp, listings.toList())

    private fun service(readers: Map<Marketplace, VersionReader>, vararg products: Product) =
        MarketplaceVersionService(readers, records, { products.toList() }, { changes++ }, clock)

    private val found = VersionRead.Found("1.2.3", null)

    @Test
    fun `a Voxel outage leaves the BuiltByBit value updated and the Voxel value as it was`() = runBlocking {
        val voxelReader = VersionReader { VersionRead.Found("1.0", null) }
        var voxelUp = true
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { found }, Marketplace.POLYMART to VersionReader { if (voxelUp) voxelReader.latest(it) else VersionRead.Failed("unavailable") }),
            product(1, bbb(5), voxel(7)),
        )
        service.pass()
        voxelUp = false
        clock.advance(Duration.ofMinutes(15))
        service.pass()

        val bbbRow = checkNotNull(records.rows[1L to Marketplace.BUILTBYBIT])
        val voxelRow = checkNotNull(records.rows[1L to Marketplace.POLYMART])
        assertEquals(clock.instant(), bbbRow.checkedAt)
        assertEquals("1.0", voxelRow.version)
        assertEquals("unavailable", voxelRow.failure)
        assertEquals(clock.instant().minus(Duration.ofMinutes(15)), voxelRow.checkedAt)
    }

    @Test
    fun `a rate limit stops its own marketplace for the pass and no other`() = runBlocking {
        val voxelCalls = AtomicInteger()
        val bbbCalls = AtomicInteger()
        val service = service(
            mapOf(
                Marketplace.BUILTBYBIT to VersionReader { bbbCalls.incrementAndGet(); found },
                Marketplace.POLYMART to VersionReader { voxelCalls.incrementAndGet(); VersionRead.RateLimited(Duration.ofSeconds(30)) },
            ),
            product(1, bbb(5), voxel(7)),
            product(2, bbb(6), voxel(8)),
        )

        service.pass()

        assertEquals(1, voxelCalls.get())
        assertEquals(2, bbbCalls.get())
        assertNull(records.rows[1L to Marketplace.POLYMART])
    }

    @Test
    fun `a reader that throws costs that listing only`() = runBlocking {
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { id -> if (id == "5") error("boom") else found }),
            product(1, bbb(5)),
            product(2, bbb(6)),
        )

        service.pass()

        assertEquals("unavailable", records.rows[1L to Marketplace.BUILTBYBIT]?.failure)
        assertEquals("1.2.3", records.rows[2L to Marketplace.BUILTBYBIT]?.version)
        assertEquals(1, changes)
    }

    @Test
    fun `archived products, other marketplaces and rows of removed listings are not read or kept`() = runBlocking {
        val calls = AtomicInteger()
        records.record(9, Marketplace.BUILTBYBIT, "1", found, clock.instant())
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { calls.incrementAndGet(); found }),
            product(1, bbb(5), Listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/x.9/", 0, ListingCurrency.EUR)),
            product(2, bbb(6), status = ProductStatus.ARCHIVED),
        )

        service.pass()

        assertEquals(1, calls.get())
        assertEquals(listOf(1L to Marketplace.BUILTBYBIT), records.rows.keys.toList())
    }

    @Test
    fun `a pass and a refresh of one listing at once read the marketplace once`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { calls.incrementAndGet(); gate.await(); found }),
            product(1, bbb(5)),
        )
        val pass = launch { service.pass() }
        yield()
        var refreshed: RefreshResult? = null
        val refresh = launch { refreshed = service.refresh("p1", Marketplace.BUILTBYBIT) }
        yield()
        gate.complete(Unit)
        pass.join()
        refresh.join()

        assertEquals(1, calls.get())
        val done = assertIs<RefreshResult.Done>(refreshed)
        assertEquals("1.2.3", done.version?.version)
        assertEquals(RefreshResult.Done.Outcome.UPDATED, done.outcome)
    }

    @Test
    fun `a refresh that waited behind a failing read reports that failure`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { calls.incrementAndGet(); gate.await(); VersionRead.Failed("missing") }),
            product(1, bbb(5)),
        )
        val pass = launch { service.pass() }
        yield()
        var refreshed: RefreshResult? = null
        val refresh = launch { refreshed = service.refresh("p1", Marketplace.BUILTBYBIT) }
        yield()
        gate.complete(Unit)
        pass.join()
        refresh.join()

        assertEquals(1, calls.get())
        assertEquals(RefreshResult.Done.Outcome.FAILED, assertIs<RefreshResult.Done>(refreshed).outcome)
    }

    @Test
    fun `a refresh of an archived product is unknown and reads nothing`() = runBlocking {
        val calls = AtomicInteger()
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { calls.incrementAndGet(); found }),
            product(1, bbb(5), status = ProductStatus.ARCHIVED),
        )

        assertEquals(RefreshResult.UnknownProduct, service.refresh("p1", Marketplace.BUILTBYBIT))
        assertEquals(0, calls.get())
    }

    @Test
    fun `a store that rejects one listing does not stop the pass`() = runBlocking {
        records.unwritable += 1L
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { found }),
            product(1, bbb(5)),
            product(2, bbb(6)),
        )

        service.pass()

        assertNull(records.rows[1L to Marketplace.BUILTBYBIT])
        assertEquals("1.2.3", records.rows[2L to Marketplace.BUILTBYBIT]?.version)
        assertEquals(1, changes)
    }

    @Test
    fun `a refresh whose write the store rejects reports the store failure, with or without a stored row`() = runBlocking {
        val service = service(mapOf(Marketplace.BUILTBYBIT to VersionReader { found }), product(1, bbb(5)))
        records.unwritable += 1L

        assertEquals(RefreshResult.StoreFailed, service.refresh("p1", Marketplace.BUILTBYBIT))

        records.unwritable.clear()
        assertIs<RefreshResult.Done>(service.refresh("p1", Marketplace.BUILTBYBIT))
        records.unwritable += 1L
        assertEquals(RefreshResult.StoreFailed, service.refresh("p1", Marketplace.BUILTBYBIT))
    }

    @Test
    fun `a refresh that waited behind a read whose write failed reports the store failure`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        records.unwritable += 1L
        val service = service(
            mapOf(Marketplace.BUILTBYBIT to VersionReader { calls.incrementAndGet(); gate.await(); found }),
            product(1, bbb(5)),
        )
        val pass = launch { service.pass() }
        yield()
        var refreshed: RefreshResult? = null
        val refresh = launch { refreshed = service.refresh("p1", Marketplace.BUILTBYBIT) }
        yield()
        gate.complete(Unit)
        pass.join()
        refresh.join()

        assertEquals(1, calls.get())
        assertEquals(RefreshResult.StoreFailed, refreshed)
    }

    @Test
    fun `a refresh answers updated, unchanged and failed, and names what cannot be refreshed`() = runBlocking {
        var next: VersionRead = found
        val service = service(mapOf(Marketplace.BUILTBYBIT to VersionReader { next }), product(1, bbb(5), voxel(7)))

        suspend fun outcome() = assertIs<RefreshResult.Done>(service.refresh("p1", Marketplace.BUILTBYBIT)).outcome

        assertEquals(RefreshResult.Done.Outcome.UPDATED, outcome())
        assertEquals(RefreshResult.Done.Outcome.UNCHANGED, outcome())
        next = VersionRead.Failed("missing")
        assertEquals(RefreshResult.Done.Outcome.FAILED, outcome())
        next = VersionRead.RateLimited(Duration.ofSeconds(5))
        assertEquals(RefreshResult.Done.Outcome.RATE_LIMITED, outcome())
        assertEquals(RefreshResult.UnknownProduct, service.refresh("nope", Marketplace.BUILTBYBIT))
        assertEquals(RefreshResult.NoListing, service.refresh("p1", Marketplace.SPIGOTMC))
        assertEquals(RefreshResult.Unavailable, service.refresh("p1", Marketplace.POLYMART))
    }
}
