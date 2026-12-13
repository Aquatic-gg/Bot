package gg.aquatic.bot.api.hook

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.config.RebuildHookConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class RebuildHookTest {
    private val secret = "rebuild-hook-secret-0123456789abcdef"
    private val url = "https://site.example/hooks/rebuild?token=querysentinel"
    private val config = RebuildHookConfig(url, secret)
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_700_000_000), ZoneOffset.UTC)

    private class Post(val url: String, val headers: Map<String, String>, val body: String)

    private class ScriptedTransport(private val answer: suspend (Int) -> Int) : HookTransport {
        val posts = mutableListOf<Post>()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): Int {
            posts += Post(url, headers, body)
            return answer(posts.size)
        }
    }

    private fun TestScope.hook(transport: HookTransport) =
        RebuildHook(config, transport, clock, StandardTestDispatcher(testScheduler))

    private fun captureLog(): Pair<ListAppender<ILoggingEvent>, Logger> {
        val logger = LoggerFactory.getLogger(RebuildHook::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        return appender to logger
    }

    @Test
    fun `five signals within a second are one signed POST with the contract headers`() = runTest {
        val transport = ScriptedTransport { 200 }
        val hook = hook(transport)
        hook.start()

        repeat(5) {
            hook.changed()
            advanceTimeBy(200.milliseconds)
        }
        advanceUntilIdle()

        val post = transport.posts.single()
        assertEquals(url, post.url)
        assertEquals("""{"event":"registry.changed"}""", post.body)
        assertEquals("1700000000", post.headers["X-Bot-Timestamp"])
        assertEquals("ff5acc5fc09761f9741f36f29bc085f11562c482d2acc6873737423e002c681d", post.headers["X-Bot-Signature"])
        hook.stop()
    }

    @Test
    fun `a signal during a send triggers exactly one more POST`() = runTest {
        val release = CompletableDeferred<Unit>()
        val transport = ScriptedTransport { number ->
            if (number == 1) release.await()
            200
        }
        val hook = hook(transport)
        hook.start()
        hook.changed()
        advanceTimeBy(2_500.milliseconds)
        assertEquals(1, transport.posts.size)

        hook.changed()
        hook.changed()
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, transport.posts.size)
        hook.stop()
    }

    @Test
    fun `a 500 is tried three times with 1 s and 5 s backoff and then dropped, and the log holds no secret`() = runTest {
        val (appender, logger) = captureLog()
        val transport = ScriptedTransport { 500 }
        val hook = hook(transport)
        hook.start()

        hook.changed()
        advanceUntilIdle()

        assertEquals(3, transport.posts.size)
        assertEquals(2_000 + 1_000 + 5_000, currentTime.toInt())
        val logged = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        logger.detachAppender(appender)
        assertFalse(secret in logged)
        assertFalse("querysentinel" in logged)
        assertFalse("ff5acc5f" in logged)
        assertFalse("/hooks/rebuild" in logged)
        hook.stop()
    }

    @Test
    fun `an exception is logged by class only and retried`() = runTest {
        val (appender, logger) = captureLog()
        val transport = ScriptedTransport { number ->
            if (number == 1) error("connect to $url with $secret failed")
            204
        }
        val hook = hook(transport)
        hook.start()

        hook.changed()
        advanceUntilIdle()

        val logged = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        logger.detachAppender(appender)
        assertEquals(2, transport.posts.size)
        assertFalse(secret in logged)
        assertFalse("querysentinel" in logged)
        hook.stop()
    }

    @Test
    fun `a 400 is not retried but a 429 is`() = runTest {
        val refused = ScriptedTransport { 400 }
        val first = hook(refused)
        first.start()
        first.changed()
        advanceUntilIdle()
        first.stop()

        val limited = ScriptedTransport { number -> if (number == 1) 429 else 200 }
        val second = hook(limited)
        second.start()
        second.changed()
        advanceUntilIdle()
        second.stop()

        assertEquals(1, refused.posts.size)
        assertEquals(2, limited.posts.size)
    }

    @Test
    fun `a send that never answers is cut off after 5 seconds and counts as a failed attempt`() = runTest {
        val transport = ScriptedTransport { number ->
            if (number == 1) delay(60_000)
            200
        }
        val hook = hook(transport)
        hook.start()

        hook.changed()
        advanceUntilIdle()

        assertEquals(2, transport.posts.size)
        assertEquals(2_000 + 5_000 + 1_000, currentTime.toInt())
        hook.stop()
    }

    @Test
    fun `a send on the wire at stop gets one second to be answered`() = runTest {
        var answered = false
        val transport = ScriptedTransport {
            delay(600)
            answered = true
            200
        }
        val hook = hook(transport)
        hook.start()
        hook.changed()
        advanceTimeBy(2_100.milliseconds)
        assertEquals(1, transport.posts.size)

        var stoppedAt = -1L
        val stopping = launch {
            hook.stop()
            stoppedAt = currentTime
        }
        advanceUntilIdle()
        stopping.join()

        assertTrue(answered)
        assertEquals(2_000 + 600L, stoppedAt)
    }

    @Test
    fun `a send that is still unanswered after the grace does not hold the stop longer than that`() = runTest {
        val transport = ScriptedTransport {
            delay(60_000)
            200
        }
        val hook = hook(transport)
        hook.start()
        hook.changed()
        advanceTimeBy(2_100.milliseconds)

        var stoppedAt = -1L
        val stopping = launch {
            hook.stop()
            stoppedAt = currentTime
        }
        advanceUntilIdle()
        stopping.join()

        assertEquals(2_100 + RebuildHook.STOP_GRACE.inWholeMilliseconds, stoppedAt)
        assertTrue(hook.stopTimeout > RebuildHook.STOP_GRACE)
    }

    @Test
    fun `a signal still waiting at stop is dropped`() = runTest {
        val transport = ScriptedTransport { 200 }
        val hook = hook(transport)
        hook.start()

        hook.changed()
        advanceTimeBy(500.milliseconds)
        hook.stop()
        advanceUntilIdle()

        assertEquals(0, transport.posts.size)
    }
}
