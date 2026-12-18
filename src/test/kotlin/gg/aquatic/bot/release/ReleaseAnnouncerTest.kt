package gg.aquatic.bot.release

import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    private class StubChangelog : ReleaseChangelog(null) {
        @Volatile
        var decision: ChangelogDecision? = null
        val asked = AtomicInteger()

        override suspend fun resolve(product: Product, claim: ReleaseClaim, now: Instant): ChangelogDecision {
            asked.incrementAndGet()
            return decision ?: super.resolve(product, claim, now)
        }
    }

    private val changelog = StubChangelog()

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
    )

    @AfterTest
    fun stop() = runBlocking { announcer.stop() }

    private fun claim(tag: String = "v1.2.0") =
        ReleaseClaim(1, tag, "d-1", "Crates $tag", "- faster", "https://github.com/aquatic-gg/crates/releases/tag/$tag", published, clock.instant())

    private fun submit(claim: ReleaseClaim): Boolean = runBlocking {
        claims.claim(claim)
        announcer.enqueue(claim)
    }

    private fun await(condition: () -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!condition()) delay(5) }
    }

    @Test
    fun `a claim is posted once with its ping role, then recorded and the showcase refreshed`() {
        runBlocking { announcer.start() }

        submit(claim())
        await { refreshed.isNotEmpty() }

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
        await { channel.posts.isNotEmpty() }

        assertEquals(null, channel.posts.single().pingRoleId)
    }

    private val waiting = ChangelogDecision.Wait("no BuiltByBit update for this version")
    private val bbbPost = ChangelogDecision.Post("Crates v1.2.0 - Faster", "converted text", "https://builtbybit.com/resources/crates.1/")

    private fun pendingCount() = runBlocking { claims.pending(clock.instant().plusSeconds(60), ReleaseRetryJob.MAX_ATTEMPTS) }.size

    @Test
    fun `a claim without its update waits with no attempt counted and nothing posted`() {
        changelog.decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        runBlocking { claims.claim(queued) }

        repeat(ReleaseRetryJob.MAX_ATTEMPTS + 2) {
            announcer.enqueue(queued)
            await { changelog.asked.get() == it + 1 }
            runBlocking { delay(20) }
        }

        assertTrue(channel.posts.isEmpty())
        assertEquals(0, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertEquals(1, pendingCount())
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `a held claim posts once the update appears`() {
        changelog.decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        submit(queued)
        await { changelog.asked.get() == 1 }
        runBlocking { delay(30) }

        changelog.decision = bbbPost
        announcer.enqueue(queued)
        await { refreshed.isNotEmpty() }

        assertEquals(listOf(ReleaseAnnouncement(bbbPost.title, bbbPost.body, bbbPost.url, 900L)), channel.posts)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
    }

    @Test
    fun `a held claim queued twice posts once`() {
        changelog.decision = waiting
        runBlocking { announcer.start() }
        val queued = claim()
        submit(queued)
        await { changelog.asked.get() == 1 }
        runBlocking { delay(30) }

        changelog.decision = bbbPost
        announcer.enqueue(queued)
        announcer.enqueue(queued)
        await { refreshed.isNotEmpty() }
        runBlocking { delay(50) }

        assertEquals(1, channel.posts.size)
    }

    @Test
    fun `the release is posted without a changelog when the decision after the hold says so`() {
        changelog.decision = ChangelogDecision.Post("Crates v1.2.0", ReleaseText.NO_BBB_CHANGELOG, "https://builtbybit.com/resources/crates.1/")
        runBlocking { announcer.start() }

        submit(claim())
        await { refreshed.isNotEmpty() }

        assertEquals(ReleaseText.NO_BBB_CHANGELOG, channel.posts.single().description)
    }

    @Test
    fun `a product without a BuiltByBit listing posts the stored body`() {
        runBlocking { announcer.start() }

        submit(claim())
        await { refreshed.isNotEmpty() }

        assertEquals("- faster", channel.posts.single().description)
        assertEquals("https://github.com/aquatic-gg/crates/releases/tag/v1.2.0", channel.posts.single().url)
    }

    @Test
    fun `a failed post stays pending with one attempt counted and posts nothing else`() {
        channel.failNext(1)
        runBlocking { announcer.start() }

        submit(claim())
        await { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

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
        await { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

        runBlocking { delay(30) }

        announcer.enqueue(queued)
        announcer.enqueue(queued)
        await { refreshed.isNotEmpty() }
        runBlocking { delay(50) }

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
        await { refreshed.isNotEmpty() }
        runBlocking { delay(50) }

        assertTrue(first)
        assertFalse(second)
        assertEquals(1, channel.posts.size)
    }

    @Test
    fun `a failing showcase refresh does not undo or repeat the post`() {
        refreshFails = true
        runBlocking { announcer.start() }

        submit(claim())
        await { recorded.isNotEmpty() }
        runBlocking { delay(50) }

        assertEquals(1, channel.posts.size)
        assertEquals(ReleaseClaimStatus.POSTED, runBlocking { claims.find(1, "v1.2.0") }?.status)
    }

    @Test
    fun `an archived product is dropped and nothing is posted`() {
        registry = listOf(product(1, "Crates", status = ProductStatus.ARCHIVED))
        runBlocking { announcer.start() }

        submit(claim())
        await { runBlocking { claims.find(1, "v1.2.0") }?.status == ReleaseClaimStatus.DROPPED }

        assertTrue(channel.posts.isEmpty())
    }

    @Test
    fun `a channel the bot cannot reach posts nothing and keeps every attempt`() {
        channel.available = false
        runBlocking { announcer.start() }
        val queued = claim()

        submit(queued)
        runBlocking { delay(100) }
        channel.available = true
        runBlocking { delay(30) }
        announcer.enqueue(queued)
        await { refreshed.isNotEmpty() }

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
            runBlocking { delay(30) }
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
            await { runBlocking { claims.find(1, "v1.2.0") }?.attempts == it + 1 }
            runBlocking { delay(30) }
        }

        assertEquals(ReleaseRetryJob.MAX_ATTEMPTS, runBlocking { claims.find(1, "v1.2.0") }?.attempts)
        assertTrue(runBlocking { claims.pending(clock.instant().plusSeconds(60), ReleaseRetryJob.MAX_ATTEMPTS) }.isEmpty())
    }

    @Test
    fun `an unusable channel posts nothing and counts the attempt`() {
        channel.problems = listOf("missing Send Messages on the release channel")
        runBlocking { announcer.start() }

        submit(claim())
        await { runBlocking { claims.find(1, "v1.2.0") }?.attempts == 1 }

        assertTrue(channel.posts.isEmpty())
    }
}
