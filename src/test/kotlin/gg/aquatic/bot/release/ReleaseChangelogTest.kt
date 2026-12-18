package gg.aquatic.bot.release

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdateClient
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class ReleaseChangelogTest {
    private val base = "https://api.builtbybit.com/v2/resources/creator"
    private val listingUrl = "https://builtbybit.com/resources/crates.42/"
    private val claimedAt = Instant.parse("2026-03-01T12:00:00Z")
    private val claim = ReleaseClaim(1, "v1.2.0", "d-1", "Crates v1.2.0", "- github text", "https://github.com/x/y/releases/tag/v1.2.0", claimedAt, claimedAt)
    private val withListing = product(1, "Crates").copy(listings = listOf(Listing(Marketplace.BUILTBYBIT, listingUrl, 0, ListingCurrency.USD)))

    private fun fixture(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/release/$name")) { "missing fixture $name" }.use { it.readBytes().decodeToString() }

    private fun fetcher(updates: String) = FakeFetcher()
        .answerJson("$base/versions?resource_ids=42&page=1&per_page=100", fixture("builtbybit-versions.json"))
        .answerJson("$base/updates?resource_ids=42&page=1&per_page=100", fixture(updates))

    private fun resolve(fetcher: Fetcher, at: Instant = claimedAt, product: Product = withListing) =
        runBlocking { ReleaseChangelog(BuiltByBitUpdateClient(fetcher, "test-token-not-real")).resolve(product, claim, at) }

    @Test
    fun `the matching update is posted with the listing as the link`() {
        val decision = assertIs<ChangelogDecision.Post>(resolve(fetcher("builtbybit-updates-match.json")))

        assertEquals("Crates v1.2.0 - Spring update", decision.title)
        assertEquals("**New**\n\n- Crates", decision.body)
        assertEquals(listingUrl, decision.url)
    }

    @Test
    fun `a version without its update waits, then posts without a changelog after the hold`() {
        val fetcher = fetcher("builtbybit-updates-other-version.json")

        assertIs<ChangelogDecision.Wait>(resolve(fetcher))
        assertIs<ChangelogDecision.Wait>(resolve(fetcher, claimedAt.plus(ReleaseChangelog.HOLD).minusSeconds(1)))
        assertEquals(
            ChangelogDecision.Post("Crates v1.2.0", ReleaseText.NO_BBB_CHANGELOG, listingUrl),
            resolve(fetcher, claimedAt.plus(ReleaseChangelog.HOLD)),
        )
    }

    @Test
    fun `a failing or rate limited read waits`() {
        val failing = FakeFetcher().answer("$base/versions?resource_ids=42&page=1&per_page=100", FetchResult.Timeout)
        val limited = FakeFetcher().answer("$base/versions?resource_ids=42&page=1&per_page=100", FetchResult.Status(429, null))

        assertIs<ChangelogDecision.Wait>(resolve(failing))
        assertIs<ChangelogDecision.Wait>(resolve(limited, claimedAt.plus(Duration.ofHours(1))))
    }

    @Test
    fun `a product without a BuiltByBit listing posts the stored body`() {
        val fetcher = FakeFetcher()

        assertEquals(
            ChangelogDecision.Post("Crates v1.2.0", "- github text", "https://github.com/x/y/releases/tag/v1.2.0"),
            resolve(fetcher, product = product(1, "Crates")),
        )
        assertEquals(0, fetcher.requests.size)
    }

    @Test
    fun `a bot without a token posts the stored body`() {
        val decision = runBlocking { ReleaseChangelog(null).resolve(withListing, claim, claimedAt) }
        assertEquals(ChangelogDecision.Post("Crates v1.2.0", "- github text", "https://github.com/x/y/releases/tag/v1.2.0"), decision)
    }

    @Test
    fun `the posted update text breaks its mentions but keeps an https link`() {
        val decision = assertIs<ChangelogDecision.Post>(resolve(fetcher("builtbybit-updates-mentions.json")))

        assertEquals("@\u200Beveryone \\<\u200B@\u200B123\\> \\<\u200B@\u200B&456\\> [hi](<https://evil.example/x>)", decision.body)
    }

    @Test
    fun `an update with a bracket word that grows in lower case is posted as text`() {
        val decision = assertIs<ChangelogDecision.Post>(resolve(fetcher("builtbybit-updates-dotted-i.json")))

        assertEquals("Changes for \\[\u0130stanbul\\] servers \\[/\u0130\\]", decision.body)
    }

    @Test
    fun `a failure while the update is read or converted posts the release at once without a changelog and logs only its class`() {
        val log = LoggerFactory.getLogger(ReleaseChangelog::class.java) as Logger
        val logged = ListAppender<ILoggingEvent>().also { it.start() }
        log.addAppender(logged)

        val decision = try {
            resolve(Fetcher { throw IllegalStateException("text of the update") })
        } finally {
            log.detachAppender(logged)
        }

        assertEquals(ChangelogDecision.Post("Crates v1.2.0", ReleaseText.NO_BBB_CHANGELOG, listingUrl), decision)
        val warning = logged.list.single()
        assertContains(warning.formattedMessage, "IllegalStateException")
        assertFalse(warning.formattedMessage.contains("text of the update"), warning.formattedMessage)
        assertNull(warning.throwableProxy)
    }
}
