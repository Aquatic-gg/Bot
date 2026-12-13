package gg.aquatic.bot.showcase

import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.showcase.ShowcaseFixtures.listing
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.stats.InMemoryStatsStore
import gg.aquatic.bot.stats.MarketStats
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ShowcaseServiceTest {
    private var virtualNow = 0L
    private val clock = MutableClock()
    private val stats = InMemoryStatsStore()
    private val store = InMemoryShowcaseMessageStore()
    private val channel = FakeShowcaseChannel(now = { virtualNow })
    private var registry: List<Product> = listOf(product(1, "Crates"), product(2, "Weather"))

    private fun service(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) = ShowcaseService(
        { registry }, stats, store, channel, ShowcaseRenderer(), clock,
        RoleChangeLimiter(4, 5_000, { virtualNow }, { virtualNow += it }),
        dispatcher,
    )

    private fun pass(service: ShowcaseService = service()) = runBlocking { service.pass() }

    private fun rowOf(id: Long) = runBlocking { store.find(ShowcaseSlot.product(id)) }

    private fun titles() = channel.standing().values.map { it.title }

    private fun writes() = channel.calls.filter { it != "history" }

    @Test
    fun `every active product gets exactly one message and an archived one none`() {
        registry = listOf(product(1, "Crates"), product(2, "Weather"), product(3, "Old", status = ProductStatus.ARCHIVED))

        pass()

        assertEquals(listOf("send:Crates", "send:Weather"), writes())
        assertEquals(listOf("Crates", "Weather"), titles())
        assertEquals(channel.standing().keys.toList(), listOf(rowOf(1)?.messageId, rowOf(2)?.messageId))
    }

    @Test
    fun `the ping menu message exists while an active product has a ping role and is deleted when none has`() {
        registry = listOf(product(1, "Crates", pingRoleId = 70), product(2, "Weather"))

        pass()

        assertEquals(listOf("Crates", "Weather", "Release pings"), titles())
        val menu = checkNotNull(runBlocking { store.find(ShowcaseSlot.PING_MENU) })
        assertEquals("pings:open", channel.cardOf(menu.messageId)?.action?.customId)

        registry = listOf(product(1, "Crates", pingRoleId = 70, status = ProductStatus.ARCHIVED), product(2, "Weather"))
        pass()

        assertEquals(listOf("Weather"), titles())
        assertNull(runBlocking { store.find(ShowcaseSlot.PING_MENU) })
    }

    @Test
    fun `a second pass over unchanged products touches nothing`() {
        pass()
        channel.calls.clear()

        pass()

        assertEquals(listOf("history"), channel.calls)
    }

    @Test
    fun `a changed card is edited in place, not posted again`() {
        pass()
        val before = rowOf(1)
        channel.calls.clear()
        runBlocking { stats.saveMarket(1, MarketStats("spiget:1", "2.0.0", fetchedAt = Instant.parse("2026-01-02T00:00:00Z"))) }
        clock.advance(Duration.ofDays(1))

        pass()

        assertEquals(listOf("history", "edit:${before?.messageId}"), channel.calls)
        assertEquals(before?.messageId, rowOf(1)?.messageId)
        assertEquals("2.0.0", channel.cardOf(checkNotNull(before).messageId)?.fields?.single()?.value)
        assertNotEquals(before.contentHash, rowOf(1)?.contentHash)
        assertEquals(clock.instant(), rowOf(1)?.updatedAt)
    }

    @Test
    fun `a message deleted by hand is posted again at the next pass`() {
        pass()
        val gone = checkNotNull(rowOf(1)).messageId
        channel.deleteByHand(gone)
        channel.calls.clear()

        pass()

        assertEquals(listOf("history", "send:Crates"), channel.calls)
        assertNotEquals(gone, rowOf(1)?.messageId)
        assertEquals(listOf("Weather", "Crates"), titles())
    }

    @Test
    fun `an edit that finds the message gone posts it anew`() {
        pass()
        val gone = checkNotNull(rowOf(1)).messageId
        runBlocking { stats.saveMarket(1, MarketStats("spiget:1", "2.0.0")) }
        channel.deleteByHand(gone)
        channel.calls.clear()

        runBlocking { service().refresh(1) }

        assertEquals(listOf("edit:$gone", "send:Crates"), channel.calls)
        assertNotEquals(gone, rowOf(1)?.messageId)
    }

    @Test
    fun `a pass that cannot see the whole history asks Discord before it posts a second message`() {
        pass()
        val lost = checkNotNull(rowOf(2)).messageId
        channel.historyCut = true
        channel.deleteByHand(lost)
        channel.calls.clear()

        pass()

        assertEquals(listOf("history", "edit:$lost", "send:Weather"), channel.calls)
        assertEquals(listOf("Crates", "Weather"), titles())
    }

    @Test
    fun `an archived product's message is deleted and forgotten`() {
        pass()
        val gone = checkNotNull(rowOf(2)).messageId
        registry = listOf(product(1, "Crates"), product(2, "Weather", status = ProductStatus.ARCHIVED))
        channel.calls.clear()

        pass()

        assertEquals(listOf("history", "delete:$gone"), channel.calls)
        assertNull(rowOf(2))
        assertEquals(listOf("Crates"), titles())
    }

    @Test
    fun `a product added to the registry appears at the next pass and the others stay`() {
        pass()
        registry = registry + product(3, "Tags")
        channel.calls.clear()

        pass()

        assertEquals(listOf("history", "send:Tags"), channel.calls)
        assertNotNull(rowOf(3))
    }

    @Test
    fun `a marked message nothing refers to is deleted but another message of the bot is kept`() {
        val orphan = channel.seed(ShowcaseCard("Crates"))
        val other = channel.seed(ShowcaseCard("Panel"), marked = false)
        registry = listOf(product(1, "Crates"))

        pass()

        assertEquals(listOf("send:Crates", "delete:$orphan"), writes())
        assertTrue(other in channel.standing())
        assertEquals(1, channel.standing().values.count { it.title == "Crates" })
    }

    @Test
    fun `a message remembered in another channel is replaced here`() {
        pass()
        val old = checkNotNull(rowOf(1))
        runBlocking { store.save(old.copy(channelId = 1L)) }
        channel.calls.clear()

        pass()

        assertEquals(listOf("history", "send:Crates", "delete:${old.messageId}"), channel.calls)
        assertEquals(FakeShowcaseChannel.CHANNEL, rowOf(1)?.channelId)
        assertEquals(listOf("Weather", "Crates"), titles())
    }

    @Test
    fun `an unusable channel posts and deletes nothing`() {
        channel.problems = listOf("missing Embed Links")

        pass()

        assertEquals(emptyList(), channel.calls)
        assertNull(rowOf(1))
    }

    @Test
    fun `a refresh of one product leaves the rest of the channel alone and reads no history`() {
        pass()
        runBlocking { stats.saveMarket(2, MarketStats("spiget:2", "9.9.9")) }
        channel.calls.clear()

        runBlocking { service().refresh(2) }

        assertEquals(listOf("edit:${rowOf(2)?.messageId}"), channel.calls)
    }

    @Test
    fun `a refresh of an archived or unknown product does nothing`() {
        registry = listOf(product(1, "Crates", status = ProductStatus.ARCHIVED))

        runBlocking {
            service().refresh(1)
            service().refresh(99)
        }

        assertEquals(emptyList(), channel.calls)
    }

    @Test
    fun `discord writes are paced to four per five seconds`() {
        registry = (1L..9L).map { product(it, "P$it", listings = listOf(listing())) }

        pass()

        assertEquals(listOf(0L, 0L, 0L, 0L, 5_000L, 5_000L, 5_000L, 5_000L, 10_000L), channel.writeTimes)
    }

    @Test
    fun `a registry change signals a pass on the worker and a stop ends it`() = runTest {
        val service = service(UnconfinedTestDispatcher(testScheduler))
        service.start()

        service.changed()
        testScheduler.runCurrent()

        assertEquals(listOf("send:Crates", "send:Weather"), writes())
        service.stop()
    }

    @Test
    fun `the job runs a whole pass`() {
        val job = ShowcaseJob(service())

        runBlocking { job.run() }

        assertEquals(2, writes().size)
    }
}
