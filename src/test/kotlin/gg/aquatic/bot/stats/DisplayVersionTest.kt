package gg.aquatic.bot.stats

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DisplayVersionTest {
    private val at = Instant.parse("2026-03-01T12:00:00Z")

    private fun stats(market: String?, changedAt: Instant?, release: String?) = ProductStats(
        1,
        MarketStats(sourceRef = "spiget:1", version = market, versionChangedAt = changedAt),
        release = release?.let { ReleaseStats(it, at) },
    )

    @Test
    fun `without a release the marketplace version is shown`() {
        assertEquals("1.4.0", DisplayVersion.of(stats("1.4.0", null, null)))
    }

    @Test
    fun `nothing stored gives no version`() {
        assertNull(DisplayVersion.of(null))
        assertNull(DisplayVersion.of(ProductStats(1)))
    }

    @Test
    fun `a release leads a marketplace that has not changed since`() {
        assertEquals("v1.5.0", DisplayVersion.of(stats("1.4.0", null, "v1.5.0")))
        assertEquals("v1.5.0", DisplayVersion.of(stats("1.4.0", at.minusSeconds(60), "v1.5.0")))
        assertEquals("v1.5.0", DisplayVersion.of(stats("1.4.0", at, "v1.5.0")))
    }

    @Test
    fun `a marketplace version that changed after the release takes over`() {
        assertEquals("1.5.1", DisplayVersion.of(stats("1.5.1", at.plusSeconds(1), "v1.5.0")))
    }

    @Test
    fun `a release is shown when the marketplace has no version at all`() {
        assertEquals("v1.5.0", DisplayVersion.of(stats(null, null, "v1.5.0")))
    }
}
