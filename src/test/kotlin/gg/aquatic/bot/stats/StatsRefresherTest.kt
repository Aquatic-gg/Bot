package gg.aquatic.bot.stats

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.stats.source.MarketSnapshot
import gg.aquatic.bot.stats.source.ServerSnapshot
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceResult
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class StatsRefresherTest {
    private val clock = MutableClock()
    private val store = InMemoryStatsStore()
    private val market = FakeStatsSource()
    private val servers = FakeServerStatsSource()
    private var registry = listOf(product())
    private val logger = LoggerFactory.getLogger(StatsRefresher::class.java) as Logger
    private val appender = ListAppender<ILoggingEvent>().also { it.start() }

    @BeforeEach
    fun capture() {
        logger.level = Level.INFO
        logger.addAppender(appender)
    }

    @AfterEach
    fun release() {
        logger.detachAppender(appender)
        logger.level = null
    }

    private fun product(
        id: Long = 1,
        slug: String = "crates",
        source: String? = "https://www.spigotmc.org/resources/crates.12345/",
        bstats: Int? = 777,
        github: String? = null,
        status: ProductStatus = ProductStatus.ACTIVE,
    ) = Product(
        id, slug, slug, null, null, source, null, status,
        OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
        emptyList(), bstats, github, null,
    )

    private fun refresher() = StatsRefresher({ registry }, store, listOf(market), servers, clock, 60.minutes)

    private fun pass(refresher: StatsRefresher = refresher()) = runBlocking { refresher.refreshDue() }

    private fun stored(id: Long = 1) = checkNotNull(runBlocking { store.find(id) })

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private val start: Instant get() = Instant.parse("2026-01-01T00:00:00Z")

    @Test
    fun `a first pass stores the marketplace and bStats numbers`() {
        pass()

        assertEquals(
            ProductStats(
                1,
                MarketStats("spiget:12345", "1.0.0", listOf("1.21"), 4.5, 10, null, start, null, null),
                ServerStats(777, 120, 3400, start),
            ),
            stored(),
        )
        assertEquals(listOf<SourceRef>(SourceRef.Spiget(12345)), market.calls)
        assertEquals(listOf(777), servers.calls)
    }

    @Test
    fun `nothing is asked again inside the interval and everything after it`() {
        val refresher = refresher()
        pass(refresher)

        clock.advance(Duration.ofMinutes(59))
        pass(refresher)
        assertEquals(1, market.calls.size)
        assertEquals(1, servers.calls.size)

        clock.advance(Duration.ofMinutes(2))
        pass(refresher)
        assertEquals(2, market.calls.size)
        assertEquals(2, servers.calls.size)
    }

    @Test
    fun `a fresh process finds the stored timestamps and asks nobody who is not due`() {
        val tenMinutesAgo = start.minus(Duration.ofMinutes(10))
        runBlocking {
            store.saveMarket(1, MarketStats("spiget:12345", "1.0.0", emptyList(), 4.0, 3, null, tenMinutesAgo))
            store.saveServers(1, ServerStats(777, 5, 6, tenMinutesAgo))
        }

        pass(refresher())

        assertEquals(emptyList(), market.calls)
        assertEquals(emptyList(), servers.calls)
        assertEquals("1.0.0", stored().market.version)
    }

    @Test
    fun `a failure keeps the last good values, is logged, and is retried after half the interval`() {
        val refresher = refresher()
        pass(refresher)
        market.answer = SourceResult.Failed("http 503")
        servers.answer = SourceResult.Failed("timeout")

        clock.advance(Duration.ofMinutes(61))
        pass(refresher)

        val failedAt = start.plus(Duration.ofMinutes(61))
        assertEquals(MarketStats("spiget:12345", "1.0.0", listOf("1.21"), 4.5, 10, null, start, failedAt, "http 503"), stored().market)
        assertEquals(ServerStats(777, 120, 3400, start, failedAt, "timeout"), stored().servers)
        assertEquals(listOf("Stats market for crates failed: http 503", "Stats servers for crates failed: timeout"), warnings())

        clock.advance(Duration.ofMinutes(29))
        pass(refresher)
        assertEquals(2, market.calls.size)
        clock.advance(Duration.ofMinutes(2))
        pass(refresher)
        assertEquals(3, market.calls.size)
    }

    @Test
    fun `a success after a failure clears the failure and keeps the version change time`() {
        val refresher = refresher()
        pass(refresher)
        clock.advance(Duration.ofMinutes(61))
        market.answer = SourceResult.Ok(MarketSnapshot("1.1.0", emptyList(), null, null))

        pass(refresher)

        assertEquals(
            MarketStats("spiget:12345", "1.1.0", listOf("1.21"), 4.5, 10, start.plus(Duration.ofMinutes(61)), start.plus(Duration.ofMinutes(61))),
            stored().market,
        )
    }

    @Test
    fun `a market failure leaves the bStats numbers alone and the other way round`() {
        val refresher = refresher()
        pass(refresher)
        clock.advance(Duration.ofMinutes(61))
        market.answer = SourceResult.Failed("http 500")

        pass(refresher)

        assertEquals(ServerStats(777, 120, 3400, start.plus(Duration.ofMinutes(61))), stored().servers)
        servers.answer = SourceResult.Failed("timeout")
        market.answer = SourceResult.Ok(MarketSnapshot("2.0.0", emptyList(), null, null))
        clock.advance(Duration.ofMinutes(61))
        pass(refresher)
        assertEquals("2.0.0", stored().market.version)
        assertEquals(120, stored().servers.servers)
    }

    @Test
    fun `bStats is not asked for a product without a plugin id`() {
        registry = listOf(product(bstats = null))

        pass()

        assertEquals(emptyList(), servers.calls)
        assertEquals(ServerStats(), stored().servers)
        assertEquals(1, market.calls.size)
    }

    @Test
    fun `a version source no provider recognises is never requested and warned of once`() {
        registry = listOf(product(source = "http://169.254.169.254/latest", bstats = null))
        val refresher = refresher()

        pass(refresher)
        clock.advance(Duration.ofHours(3))
        pass(refresher)

        assertEquals(emptyList(), market.calls)
        assertEquals(listOf("The version source of crates is not a supported marketplace page and is not fetched"), warnings())
    }

    @Test
    fun `a source without a provider behind it is not requested either`() {
        registry = listOf(product(bstats = null))
        val none = FakeStatsSource(supported = { false })

        runBlocking { StatsRefresher({ registry }, store, listOf(none), servers, clock, 60.minutes).refreshDue() }

        assertEquals(emptyList(), none.calls)
    }

    @Test
    fun `a registry github repository serves as the source when the version source is not a known page`() {
        registry = listOf(product(source = null, bstats = null, github = "aquatic-gg/crates"))

        pass()

        assertEquals(listOf<SourceRef>(SourceRef.GitHub("aquatic-gg", "crates")), market.calls)
        assertEquals(emptyList(), warnings())
    }

    @Test
    fun `a product that moves to another source drops the old numbers even when the new source fails`() {
        val refresher = refresher()
        pass(refresher)
        registry = listOf(product(source = "https://modrinth.com/plugin/crates", bstats = 888))
        market.answer = SourceResult.Failed("http 500")
        servers.answer = SourceResult.Failed("timeout")

        pass(refresher)

        assertEquals(
            MarketStats("modrinth:crates", null, emptyList(), null, null, null, null, start, "http 500"),
            stored().market,
        )
        assertEquals(ServerStats(888, null, null, null, start, "timeout"), stored().servers)
    }

    @Test
    fun `a product that loses its source or plugin id loses the stored numbers`() {
        val refresher = refresher()
        pass(refresher)
        registry = listOf(product(source = null, bstats = null))

        pass(refresher)

        assertEquals(MarketStats(), stored().market)
        assertEquals(ServerStats(), stored().servers)
    }

    @Test
    fun `a provider's retry hint is honoured beyond the normal retry`() {
        val refresher = refresher()
        market.answer = SourceResult.Failed("http 429", 3.hours)
        pass(refresher)

        clock.advance(Duration.ofMinutes(40))
        pass(refresher)
        assertEquals(1, market.calls.size)

        clock.advance(Duration.ofHours(3))
        pass(refresher)
        assertEquals(2, market.calls.size)
    }

    @Test
    fun `an unavailable source is noted once at info level and not retried at once`() {
        market.answer = SourceResult.Unavailable("no BuiltByBit token configured")
        val refresher = refresher()

        pass(refresher)
        clock.advance(Duration.ofMinutes(31))
        pass(refresher)

        assertEquals(emptyList(), warnings())
        assertEquals("no BuiltByBit token configured", stored().market.error)
        assertEquals(1, appender.list.count { it.level == Level.INFO })
    }

    @Test
    fun `an archived product is left alone`() {
        registry = listOf(product(status = ProductStatus.ARCHIVED))

        pass()

        assertEquals(emptyList(), market.calls)
        assertNull(runBlocking { store.find(1) })
    }

    @Test
    fun `refreshing one product asks its sources at once and no other product`() {
        registry = listOf(product(), product(id = 2, slug = "pets", source = "https://modrinth.com/plugin/pets", bstats = null))
        val refresher = refresher()
        pass(refresher)

        runBlocking { refresher.refresh(2) }

        assertEquals(listOf<SourceRef>(SourceRef.Spiget(12345), SourceRef.Modrinth("pets"), SourceRef.Modrinth("pets")), market.calls)
        assertEquals(1, servers.calls.size)
    }

    @Test
    fun `a recorded release is stored beside the numbers and survives their refresh`() {
        val refresher = refresher()
        pass(refresher)

        runBlocking { refresher.recordRelease(1, "v2.0.0", start.plusSeconds(5)) }
        clock.advance(Duration.ofMinutes(61))
        pass(refresher)

        assertEquals(ReleaseStats("v2.0.0", start.plusSeconds(5)), stored().release)
    }

    @Test
    fun `a registry change signal runs a pass on the worker and returns at once`() = runTest {
        val refresher = StatsRefresher({ registry }, store, listOf(market), servers, clock, 60.minutes, UnconfinedTestDispatcher(testScheduler))
        refresher.start()

        refresher.changed()
        runCurrent()

        assertEquals(1, market.calls.size)
        refresher.stop()
        assertTrue(warnings().isEmpty())
    }
}
