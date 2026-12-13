package gg.aquatic.bot.marketplace.builtbybit

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.GuardedFetcher
import gg.aquatic.bot.stats.fetch.HostResolver
import gg.aquatic.bot.stats.fetch.HostThrottle
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

class BuiltByBitRetryAfterTest {
    private var now = 1_000_000L
    private val throttle = HostThrottle(minGapMillis = 0, nowMillis = { now })
    private var requests = 0

    private fun client(retryAfter: String?): BuiltByBitClient {
        val engine = MockEngine {
            requests++
            respond("", HttpStatusCode.TooManyRequests, if (retryAfter == null) headersOf() else headersOf(HttpHeaders.RetryAfter, retryAfter))
        }
        val http = HttpClient(engine) {
            followRedirects = false
            expectSuccess = false
        }
        val resolver = HostResolver { listOf(InetAddress.getByName("1.1.1.1")) }
        val fetcher = GuardedFetcher(http, "AquaticBot/test", resolver, throttle, nowMillis = { now }, retryAfterOf = BuiltByBitClient.Companion::retryAfterOf)
        return BuiltByBitClient(fetcher, "test-token-not-real")
    }

    @Test
    fun `a retry-after of 5000 is five seconds of pause for the shared host, not an hour`() {
        val client = client("5000")

        val result = runBlocking { client.licenses(listOf(42L), listOf(7L)) }

        assertEquals(ProviderResult.RateLimited(JavaDuration.ofSeconds(5)), result)
        assertEquals(5.seconds, assertNotNull(throttle.pausedFor("api.builtbybit.com")))
    }

    @Test
    fun `the pause the rule changed is logged once with what the host asked and what was applied`() {
        val logger = LoggerFactory.getLogger(GuardedFetcher::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val before = logger.level
        logger.level = Level.DEBUG
        logger.addAppender(appender)
        try {
            runBlocking { client("5000").licenses(listOf(42L), listOf(7L)) }
        } finally {
            logger.detachAppender(appender)
            logger.level = before
        }

        val lines = appender.list.map { it.formattedMessage }.filter { "paused for" in it }
        assertEquals(1, lines.size)
        assertTrue("1h 23m 20s" in lines.single() && lines.single().endsWith("paused for 5s"), lines.single())
    }

    @Test
    fun `an absurd retry-after pauses the host for fifteen minutes at most and a missing one is a minute for the poller`() {
        val big = client("999999999")
        assertEquals(ProviderResult.RateLimited(JavaDuration.ofMinutes(15)), runBlocking { big.licenses(listOf(42L), listOf(7L)) })
        assertEquals(15.minutes, assertNotNull(throttle.pausedFor("api.builtbybit.com")))

        now += 16.minutes.inWholeMilliseconds
        val none = client(null)
        assertNull(throttle.pausedFor("api.builtbybit.com"))
        assertEquals(ProviderResult.RateLimited(JavaDuration.ofSeconds(60)), runBlocking { none.licenses(listOf(42L), listOf(7L)) })
    }
}
