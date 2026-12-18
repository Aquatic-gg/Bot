package gg.aquatic.bot.release

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReleaseAnnouncerTest {
    private val clock = MutableClock()
    private val claims = InMemoryReleaseClaims()
    private val channel = FakeReleaseChannel()
    private val recorded = CopyOnWriteArrayList<Triple<Long, String, Instant>>()
    private val refreshed = CopyOnWriteArrayList<Long>()
    private var registry: List<Product> = listOf(product(1, "Crates").copy(githubRepo = "aquatic-gg/crates", pingRoleId = 900L))
    private var refreshFails = false
    private val published = Instant.parse("2026-03-01T12:00:00Z")

    private var decision: ChangelogDecision? = null
    private val asked = AtomicInteger()

    private val changelog = ChangelogResolver { _, claim, _ ->
        asked.incrementAndGet()
        decision ?: ChangelogDecision.Post(claim.title, claim.body, claim.url)
    }

    private val announcer = ReleaseAnnouncer(
        claims,
        channel,
        { registry },
        { id, tag, at -> recorded += Triple(id, tag, at) },
        { id ->
            if (refreshFails) throw IllegalStateException("showcase down")
            refreshed += id
        },
        changelog,
        clock,
        UnconfinedTestDispatcher(),
    )

    private val announcerLog = LoggerFactory.getLogger(ReleaseAnnouncer::class.java) as Logger
    private val logged = ListAppender<ILoggingEvent>()

    @AfterTest
    fun stop() {
        announcerLog.detachAppender(logged)
        runBlocking { announcer.stop() }
    }

    private fun claim(tag: String = "v1.2.0") =
        ReleaseClaim(1, tag, "d-1", "Crates $tag", "- faster", "https://github.com/aquatic-gg/crates/releases/tag/$tag", published, clock.instant())

    private fun submit(claim: ReleaseClaim): Boolean = runBlocking {
        claims.claim(claim)
        announcer.enqueue(claim)
    }

    // The announcer runs on an unconfined test dispatcher, so everything has happened when enqueue returns.
    private fun settled(condition: () -> Boolean) = assertTrue(condition(), "the announcer has not settled")

    @Test
    fun `a claim is posted once with its ping role, then recorded and the showcase refreshed`() {
        runBlocking { announcer.start() }

        submit(claim())
        settled { refreshed.isNotEmpty() }

        assertEquals(listOf(ReleaseAnnouncement("Crates v1.2.0", "- faster", "https://github.com/aquatic-gg/crates/releases/tag/v1.2.0", 900L)), channel.posts)
        assertEquals(listOf(Triple(1L, "v1.2.0", published)), recorded)
        assertEquals(listOf(1L), refreshed)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
        assertEquals(1001L, claims.messageOf(1, "v1.2.0"))
    }

    @Test
    fun `a product without a ping role is announced without a mention`() {
        registry = listOf(product(1, "Crates"))
        runBlocking { announcer.start() }

        submit(claim())
        settled { channel.posts.isNotEmpty() }

        assertEquals(null, channel.posts.single().pingRoleId)
    }

    private val waiting = ChangelogDecision.Wait("no BuiltByBit update for this version")
    private val bbbPost = ChangelogDecision.Post("Crates v1.2.0 - Faster", "converted text", "https://builtbybit.com/resources/crates.1/")

    private fun pendingCount() = runBlocking { claims.pending(clock.instant().plusSeconds(60), ReleaseRetryJob.MAX_ATTEMPTS) }.size

    @Test
    fun `a claim without its update waits with no attempt counted and nothing posted`() {
        decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        runBlocking { claims.claim(queued) }

        repeat(ReleaseRetryJob.MAX_ATTEMPTS + 2) {
            announcer.enqueue(queued)
            settled { asked.get() == it + 1 }
        }

        assertTrue(channel.posts.isEmpty())
        assertEquals(0, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertEquals(1, pendingCount())
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `a held claim posts once the update appears`() {
        decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        submit(queued)
        settled { asked.get() == 1 }

        decision = bbbPost
        announcer.enqueue(queued)
        settled { refreshed.isNotEmpty() }

        assertEquals(listOf(ReleaseAnnouncement(bbbPost.title, bbbPost.body, bbbPost.url, 900L)), channel.posts)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
    }

    @Test
    fun `a held claim queued twice posts once`() {
        decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        submit(queued)
        settled { asked.get() == 1 }

        decision = bbbPost
        announcer.enqueue(queued)
        announcer.enqueue(queued)
        settled { refreshed.isNotEmpty() }

        assertEquals(1, channel.posts.size)
    }

    @Test
    fun `a claim held on two passes logs its hold at info once, however old the claim is`() {
        decision = waiting
        logged.start()
        announcerLog.addAppender(logged)
        runBlocking { announcer.start() }
        val queued = claim()
        runBlocking { claims.claim(queued) }
        clock.advance(Duration.ofHours(1))

        announcer.enqueue(queued)
        settled { asked.get() == 1 }
        announcer.enqueue(queued)
        settled { asked.get() == 2 }

        assertEquals(1, logged.list.count { it.level == Level.INFO })
    }

    @Test
    fun `a failed post stays pending with one attempt counted and posts nothing else`() {
        channel.failNext(1)
        runBlocking { announcer.start() }

        submit(claim())
        settled { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

        assertTrue(channel.posts.isEmpty())
        assertEquals(ReleaseClaimStatus.PENDING, runBlocking { claims.find(1, "v1.2.0") }?.status)
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `a retry after a failure posts once and does not post a second time`() {
        channel.failNext(1)
        runBlocking { announcer.start() }
        val queued = claim()
        submit(queued)
        settled { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

        announcer.enqueue(queued)
        announcer.enqueue(queued)
        settled { refreshed.isNotEmpty() }

        assertEquals(1, channel.posts.size)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
    }

    @Test
    fun `a claim queued twice before it is handled is posted once`() {
        val queued = claim()
        runBlocking { claims.claim(queued) }

        val first = announcer.enqueue(queued)
        val second = announcer.enqueue(queued)
        runBlocking { announcer.start() }
        settled { refreshed.isNotEmpty() }

        assertTrue(first)
        assertFalse(second)
        assertEquals(1, channel.posts.size)
    }

    @Test
    fun `a failing showcase refresh does not undo or repeat the post`() {
        refreshFails = true
        runBlocking { announcer.start() }

        submit(claim())
        settled { recorded.isNotEmpty() }

        assertEquals(1, channel.posts.size)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
    }

    @Test
    fun `an archived product is dropped and nothing is posted`() {
        registry = listOf(product(1, "Crates", status = ProductStatus.ARCHIVED))
        runBlocking { announcer.start() }

        submit(claim())
        settled { runBlocking { claims.find(1, "v1.2.0") }?.status == ReleaseClaimStatus.DROPPED }

        assertTrue(channel.posts.isEmpty())
    }

    @Test
    fun `a pending row of a release posted under its other spelling is dropped instead of posted or retried`() {
        runBlocking { announcer.start() }
        submit(claim("1.2.0"))
        submit(claim("1.3.0"))
        settled { channel.posts.size == 2 }
        val older = claim("v1.2.0").copy(claimedAt = clock.instant().minusSeconds(60))
        val newer = claim("v1.3.0").copy(claimedAt = clock.instant().plusSeconds(60))
        claims.legacy(older)
        claims.legacy(newer)

        announcer.enqueue(older)
        announcer.enqueue(newer)

        assertEquals(listOf("Crates 1.2.0", "Crates 1.3.0"), channel.posts.map { it.title })
        assertTrue(runBlocking { claims.pending(clock.instant().plusSeconds(3600), ReleaseRetryJob.MAX_ATTEMPTS) }.isEmpty())
    }

    @Test
    fun `a channel the bot cannot reach posts nothing and keeps every attempt`() {
        channel.available = false
        runBlocking { announcer.start() }
        val queued = claim()

        submit(queued)
        channel.available = true
        announcer.enqueue(queued)
        settled { refreshed.isNotEmpty() }

        assertEquals(0, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertEquals(1, channel.posts.size)
    }

    @Test
    fun `an unreachable channel never counts toward the attempt limit`() {
        channel.available = false
        runBlocking { announcer.start() }
        val queued = claim()
        runBlocking { claims.claim(queued) }

        repeat(ReleaseRetryJob.MAX_ATTEMPTS + 1) {
            announcer.enqueue(queued)
        }

        assertEquals(0, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertEquals(1, runBlocking { claims.pending(clock.instant().plusSeconds(60), ReleaseRetryJob.MAX_ATTEMPTS) }.size)
    }

    @Test
    fun `a claim that reaches the attempt limit is left out of the retry`() {
        channel.failNext(ReleaseRetryJob.MAX_ATTEMPTS)
        runBlocking { announcer.start() }
        val queued = claim()
        runBlocking { claims.claim(queued) }

        repeat(ReleaseRetryJob.MAX_ATTEMPTS) {
            announcer.enqueue(queued)
            settled { runBlocking { claims.find(1, "v1.2.0") }?.attempts == it + 1 }
        }

        assertEquals(ReleaseRetryJob.MAX_ATTEMPTS, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertTrue(runBlocking { claims.pending(clock.instant().plusSeconds(60), ReleaseRetryJob.MAX_ATTEMPTS) }.isEmpty())
    }

    @Test
    fun `an unusable channel posts nothing and counts the attempt`() {
        channel.problems = listOf("missing Send Messages on the release channel")
        runBlocking { announcer.start() }

        submit(claim())
        settled { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

        assertTrue(channel.posts.isEmpty())
    }
}
