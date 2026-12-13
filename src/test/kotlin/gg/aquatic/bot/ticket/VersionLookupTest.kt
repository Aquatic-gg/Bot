package gg.aquatic.bot.ticket

import gg.aquatic.bot.stats.InMemoryStatsStore
import gg.aquatic.bot.stats.MarketStats
import gg.aquatic.bot.stats.ReleaseStats
import kotlinx.coroutines.runBlocking
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VersionLookupTest {
    private val store = InMemoryStatsStore()
    private val lookup = VersionLookup(store)
    private val at = Instant.parse("2026-03-01T12:00:00Z")

    private fun latest(productId: Long = 1) = runBlocking { lookup.latest(productId) }

    @Test
    fun `the hint is the stored marketplace version and nothing is requested`() {
        runBlocking { store.saveMarket(1, MarketStats(sourceRef = "spiget:1", version = "4.3.1", fetchedAt = at)) }

        assertEquals("4.3.1", latest())
    }

    @Test
    fun `a product with nothing stored, or another product's numbers, has no hint`() {
        runBlocking { store.saveMarket(2, MarketStats(sourceRef = "spiget:2", version = "9.9.9", fetchedAt = at)) }

        assertNull(latest(1))
        assertNull(latest(3))
    }

    @Test
    fun `a release that leads the marketplace is the hint`() {
        runBlocking {
            store.saveMarket(1, MarketStats(sourceRef = "spiget:1", version = "4.3.1", fetchedAt = at))
            store.saveRelease(1, ReleaseStats("v4.4.0", at))
        }

        assertEquals("v4.4.0", latest())
    }

    @Test
    fun `the hint says latest when the reported version matches ignoring a v prefix and case`() {
        assertEquals("You run 4.2.0, the latest is 4.3.1.", VersionHint.text("4.2.0", "4.3.1"))
        assertEquals("You run v4.3.1, the latest version.", VersionHint.text("v4.3.1", "4.3.1"))
        assertEquals("You run 2.0-snapshot, the latest version.", VersionHint.text("2.0-snapshot", "2.0-SNAPSHOT"))
    }
}
