package gg.aquatic.bot.release

import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReleaseRetryJobTest {
    private val clock = MutableClock()
    private val claims = InMemoryReleaseClaims()
    private val channel = FakeReleaseChannel()
    private val announcer = ReleaseAnnouncer(
        claims, channel, { listOf(product(1, "Crates")) }, { _, _, _ -> }, { }, ReleaseChangelog(null), clock,
    )
    private val job = ReleaseRetryJob(claims, announcer, clock)

    @AfterTest
    fun stop() = runBlocking { announcer.stop() }

    private fun pendingClaim(tag: String, at: Instant = clock.instant()) =
        ReleaseClaim(1, tag, null, "Crates $tag", "text", null, at, at)

    private fun await(condition: () -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!condition()) delay(5) }
    }

    @Test
    fun `a pending claim left by a restart is posted by the next run`() {
        runBlocking {
            claims.claim(pendingClaim("v1"))
            announcer.start()
            clock.advance(Duration.ofMinutes(2))

            job.run()
        }
        await { channel.posts.isNotEmpty() }

        assertEquals(listOf("Crates v1"), channel.posts.map { it.title })
    }

    @Test
    fun `a claim made a moment ago is left to the announcer that is handling it`() {
        runBlocking {
            claims.claim(pendingClaim("v1"))
            announcer.start()

            job.run()
            delay(50)
        }

        assertTrue(channel.posts.isEmpty())
    }

    @Test
    fun `a claim is tried five times and then left alone`() {
        runBlocking {
            claims.claim(pendingClaim("v1"))
            announcer.start()
            clock.advance(Duration.ofMinutes(2))
        }
        channel.failNext(100)

        repeat(ReleaseRetryJob.MAX_ATTEMPTS) { round ->
            runBlocking { job.run() }
            await { runBlocking { claims.find(1, "v1") }?.attempts == round + 1 }
            // The worker frees the claim a moment after it counted the attempt.
            runBlocking { delay(30) }
        }
        channel.failNext(0)
        runBlocking {
            job.run()
            delay(50)
        }

        assertTrue(channel.posts.isEmpty())
        assertEquals(ReleaseClaimStatus.PENDING, runBlocking { claims.find(1, "v1") }?.status)
        assertEquals(ReleaseRetryJob.MAX_ATTEMPTS, runBlocking { claims.find(1, "v1") }?.attempts)
    }

    @Test
    fun `a posted claim is not posted again by the retry`() {
        runBlocking {
            claims.claim(pendingClaim("v1"))
            announcer.start()
            clock.advance(Duration.ofMinutes(2))
            job.run()
        }
        await { channel.posts.size == 1 }

        runBlocking {
            delay(50)
            job.run()
            delay(50)
        }

        assertEquals(1, channel.posts.size)
    }
}
