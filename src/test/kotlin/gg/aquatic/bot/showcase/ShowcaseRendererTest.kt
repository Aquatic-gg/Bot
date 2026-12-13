package gg.aquatic.bot.showcase

import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.showcase.ShowcaseFixtures.listing
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.stats.MarketStats
import gg.aquatic.bot.stats.ProductStats
import gg.aquatic.bot.stats.ReleaseStats
import gg.aquatic.bot.stats.ServerStats
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class ShowcaseRendererTest {
    private val renderer = ShowcaseRenderer()
    private val at = Instant.parse("2026-03-01T12:00:00Z")

    private fun market(
        version: String? = "1.4.0",
        mc: List<String> = listOf("1.20", "1.21"),
        rating: Double? = 4.63,
        reviews: Int? = 128,
        changedAt: Instant? = null,
    ) = MarketStats("spiget:1", version, mc, rating, reviews, changedAt, at)

    private fun stats(market: MarketStats = market(), servers: ServerStats = ServerStats(), release: ReleaseStats? = null) =
        ProductStats(1, market, servers, release)

    private fun field(card: ShowcaseCard, name: String) = card.fields.firstOrNull { it.name == name }?.value

    @Test
    fun `every field of a fully known product is rendered`() {
        val listings = listOf(
            listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.9/", 1999, ListingCurrency.USD),
            listing(Marketplace.SPIGOTMC, "https://www.spigotmc.org/resources/crates.1/", 1500, ListingCurrency.EUR),
        )

        val card = renderer.render(product(name = "Aquatic Crates", listings = listings), stats(servers = ServerStats(777, 1234, 5678, at)))

        assertEquals("Aquatic Crates", card.title)
        assertEquals(
            listOf(
                ShowcaseField("Version", "1.4.0"),
                ShowcaseField("Minecraft", "1.20, 1.21"),
                ShowcaseField("Rating", "4.6/5 (128 reviews)"),
                ShowcaseField("Usage", "1,234 servers / 5,678 players"),
            ),
            card.fields,
        )
        assertEquals(
            listOf(
                ShowcaseButton("BuiltByBit - 19.99 USD", "https://builtbybit.com/resources/crates.9/"),
                ShowcaseButton("SpigotMC - 15.00 EUR", "https://www.spigotmc.org/resources/crates.1/"),
            ),
            card.buttons,
        )
        assertEquals("Aquatic showcase", card.footer)
    }

    @Test
    fun `a product without stored numbers shows its name and buy links only`() {
        val card = renderer.render(product(listings = listOf(listing())), null)

        assertEquals(emptyList(), card.fields)
        assertEquals(1, card.buttons.size)
    }

    @Test
    fun `parts the sources did not report are left out, not shown empty`() {
        val card = renderer.render(product(), stats(market(version = null, mc = emptyList(), rating = null, reviews = null)))

        assertEquals(emptyList(), card.fields)
    }

    @Test
    fun `the registry's supported versions win over what the marketplace lists`() {
        val card = renderer.render(product(supportedVersions = "1.20-1.21.x"), stats())

        assertEquals("1.20-1.21.x", field(card, "Minecraft"))
    }

    @Test
    fun `a long list of marketplace versions is shortened to its first and last`() {
        val many = listOf("1.16", "1.17", "1.18", "1.19", "1.20", "1.21", "1.21.4")

        assertEquals("1.16-1.21.4", field(renderer.render(product(), stats(market(mc = many))), "Minecraft"))
        assertEquals("1.16, 1.17, 1.18, 1.19, 1.20, 1.21", field(renderer.render(product(), stats(market(mc = many.take(6)))), "Minecraft"))
    }

    @Test
    fun `rating and review count are worded for one, several and a missing half`() {
        fun rating(market: MarketStats) = field(renderer.render(product(), stats(market)), "Rating")

        assertEquals("4.0/5 (1 review)", rating(market(rating = 4.0, reviews = 1)))
        assertEquals("4.7/5", rating(market(rating = 4.65, reviews = null)))
        assertEquals("1,200 reviews", rating(market(rating = null, reviews = 1200)))
    }

    @Test
    fun `usage is worded for one half and for singular counts`() {
        fun usage(servers: ServerStats) = field(renderer.render(product(), stats(servers = servers)), "Usage")

        assertEquals("5 players", usage(ServerStats(1, null, 5, at)))
        assertEquals("1 server / 1 player", usage(ServerStats(1, 1, 1, at)))
        assertNull(usage(ServerStats(1, null, null, at)))
    }

    @Test
    fun `an announced release leads the marketplace version until the marketplace changes after it`() {
        val release = ReleaseStats("v1.5.0", at)

        val behind = renderer.render(product(), stats(market(version = "1.4.0", changedAt = at.minusSeconds(3600)), release = release))
        val ahead = renderer.render(product(), stats(market(version = "1.5.1", changedAt = at.plusSeconds(3600)), release = release))

        assertEquals("v1.5.0", field(behind, "Version"))
        assertEquals("1.5.1", field(ahead, "Version"))
    }

    @Test
    fun `buy buttons show Free, small prices and are at most five with valid https links`() {
        val listings = listOf(
            listing(url = "https://a.example/1", priceMinor = 0),
            listing(url = "https://a.example/2", priceMinor = 5, currency = ListingCurrency.USD),
            listing(url = "http://a.example/insecure"),
            listing(url = "https://a.example/" + "x".repeat(600)),
            listing(Marketplace.POLYMART, "https://polymart.org/3", 100),
            listing(url = "https://a.example/4"),
            listing(url = "https://a.example/5"),
            listing(url = "https://a.example/6"),
        )

        val buttons = renderer.render(product(listings = listings), null).buttons

        assertEquals(
            listOf("SpigotMC - Free", "SpigotMC - 0.05 USD", "Polymart - 1.00 EUR", "SpigotMC - 15.00 EUR", "SpigotMC - 15.00 EUR"),
            buttons.map { it.label },
        )
        assertEquals("https://a.example/1", buttons.first().url)
    }

    @Test
    fun `an over-long title is cut to what Discord accepts`() {
        val card = renderer.render(product(name = "N".repeat(300)), null)

        assertEquals(256, card.title.length)
    }

    @Test
    fun `equal numbers give the same hash and any shown change gives another`() {
        val first = renderer.render(product(), stats())
        val same = renderer.render(product(), stats(market(changedAt = at)))
        val newVersion = renderer.render(product(), stats(market(version = "1.4.1")))

        assertEquals(first.hash, same.hash)
        assertNotEquals(first.hash, newVersion.hash)
        assertEquals(64, first.hash.length)
    }
}
