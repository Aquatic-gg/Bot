package gg.aquatic.bot.marketplace.version

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.BuiltByBitLatest
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class BuiltByBitVersionReaderTest {
    private val token = "test-token-not-real"
    private val url = "https://api.builtbybit.com/v1/resources/42/versions/latest"
    private val clock = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC)

    private fun read(fetcher: FakeFetcher, id: String = "42") = runBlocking { BuiltByBitVersionReader(fetcher, token, clock).latest(id) }

    private fun answering(json: String) = FakeFetcher().answerJson(url, json)

    @Test
    fun `a version and its release time are read from the data object or the bare answer`() {
        val released = 1_780_000_000L
        val expected = VersionRead.Found("1.4.2", Instant.ofEpochSecond(released))

        assertEquals(expected, read(answering("""{"data":{"name":"1.4.2","release_date":$released}}""")))
        assertEquals(expected, read(answering("""{"name":"1.4.2","release_date":"$released"}""")))
    }

    @Test
    fun `the request carries the private token and only the allowlisted host and a small cap`() {
        val fetcher = answering("""{"name":"1.0"}""")

        read(fetcher)

        val request = fetcher.requests.single()
        assertEquals("Private $token", request.headers["Authorization"])
        assertEquals(setOf("api.builtbybit.com"), request.allowedHosts)
        assertEquals(64 * 1024, request.maxBytes)
    }

    @Test
    fun `the configured authorization scheme is the word before the token`() {
        val fetcher = answering("""{"name":"1.0"}""")

        runBlocking { BuiltByBitVersionReader(fetcher, token, clock, "Bearer").latest("42") }

        assertEquals("Bearer $token", fetcher.requests.single().headers["Authorization"])
    }

    @Test
    fun `a scheme that is not letters is refused at construction`() {
        assertFailsWith<IllegalArgumentException> { BuiltByBitVersionReader(FakeFetcher(), token, clock, "Bad scheme\r\nX") }
    }

    @Test
    fun `a release time outside 2014 to tomorrow is dropped and the version stays`() {
        assertNull(assertIs<VersionRead.Found>(read(answering("""{"name":"1.0","release_date":1000}"""))).releasedAt)
        assertNull(assertIs<VersionRead.Found>(read(answering("""{"name":"1.0","release_date":4102444800}"""))).releasedAt)
        assertNull(assertIs<VersionRead.Found>(read(answering("""{"name":"1.0"}"""))).releasedAt)
    }

    @Test
    fun `a version that is oversized, empty, carries control characters or is no string is malformed`() {
        for (name in listOf("\"${"9".repeat(65)}\"", "\"\"", "\"1.0\\n2\"", "\"1.0 beta\"", "12", "null")) {
            assertEquals(VersionRead.Failed("malformed"), read(answering("""{"name":$name}""")), name)
        }
        assertEquals(VersionRead.Failed("malformed"), read(answering("{not json")))
        assertEquals(VersionRead.Failed("malformed"), read(answering("[1]")))
    }

    @Test
    fun `statuses map to fixed failure codes and a 429 carries the clamped wait`() {
        fun status(code: Int, retry: kotlin.time.Duration? = null) = read(FakeFetcher().answer(url, FetchResult.Status(code, retry)))

        assertEquals(VersionRead.Failed("missing"), status(404))
        assertEquals(VersionRead.Failed("unauthorized"), status(401))
        assertEquals(VersionRead.Failed("unauthorized"), status(403))
        assertEquals(VersionRead.Failed("http"), status(500))
        assertEquals(VersionRead.RateLimited(Duration.ofSeconds(30)), status(429, 30.seconds))
        assertEquals(VersionRead.RateLimited(Duration.ofSeconds(60)), status(429))
    }

    @Test
    fun `transport outcomes are failures and never throw`() {
        assertEquals(VersionRead.Failed("too_large"), read(FakeFetcher().answer(url, FetchResult.TooLarge)))
        assertEquals(VersionRead.Failed("timeout"), read(FakeFetcher().answer(url, FetchResult.Timeout)))
        assertEquals(VersionRead.Failed("refused"), read(FakeFetcher().answer(url, FetchResult.Refused("host"))))
        assertEquals(VersionRead.Failed("request_failed"), read(FakeFetcher().answer(url, FetchResult.Failed("IOException"))))
    }

    @Test
    fun `an id that is not a plain number is never sent`() {
        val fetcher = FakeFetcher()

        assertEquals(VersionRead.Failed("bad_resource"), read(fetcher, "42/../x"))
        assertEquals(VersionRead.Failed("bad_resource"), read(fetcher, "0"))
        assertEquals(0, fetcher.requests.size)
    }

    @Test
    fun `the token is in no log line, whatever the answer`() {
        val logger = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val before = logger.level
        logger.level = Level.DEBUG
        logger.addAppender(appender)
        try {
            read(FakeFetcher().answer(url, FetchResult.Status(500, null)))
            read(answering("""{"name":"1.0"}"""))
        } finally {
            logger.detachAppender(appender)
            logger.level = before
        }

        assertFalse(appender.list.any { token in it.formattedMessage || "Authorization" in it.formattedMessage })
    }

    @Test
    fun `the request prints neither its token nor its url`() {
        val printed = BuiltByBitLatest.request("42", token).toString()

        assertFalse(token in printed || "42" in printed)
    }
}
