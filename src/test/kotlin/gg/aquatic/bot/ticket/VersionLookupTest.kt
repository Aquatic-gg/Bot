package gg.aquatic.bot.ticket

import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class VersionLookupTest {
    private val clock = MutableClock()
    private var requests = 0
    private var answer: suspend () -> String = { "" }
    private var status = HttpStatusCode.OK
    private var bytes: ByteArray? = null

    private val engine = MockEngine {
        requests++
        val body = bytes ?: answer().toByteArray()
        respond(body, status)
    }
    private val lookup = VersionLookup(HttpClient(engine), clock, timeout = 200.milliseconds)

    private fun latest(source: String = SOURCE) = runBlocking { lookup.latest(source) }

    @Test
    fun `the name of a json object is the latest version, its version field the fallback`() {
        answer = { """{"name":"4.3.1","version":"9"}""" }
        assertEquals("4.3.1", latest())

        clock.advance(Duration.ofHours(1))
        answer = { """{"version":"2.0-SNAPSHOT"}""" }
        assertEquals("2.0-SNAPSHOT", latest())
    }

    @Test
    fun `a plain text source gives its first line`() {
        answer = { "v1.2.3\nsecond line\n" }

        assertEquals("v1.2.3", latest())
    }

    @Test
    fun `text that is not shaped like a version gives no version`() {
        for (hostile in listOf("<html>moved</html>", "1.0 <@everyone>", "", "x".repeat(65), """{"name":"a b"}""", "{not json")) {
            clock.advance(Duration.ofHours(1))
            answer = { hostile }
            assertNull(latest(), hostile)
        }
    }

    @Test
    fun `a body over 16 KB gives no version`() {
        bytes = ByteArray(VersionLookup.MAX_BODY_BYTES + 1) { '1'.code.toByte() }

        assertNull(latest())
    }

    @Test
    fun `an error status gives no version`() {
        status = HttpStatusCode.InternalServerError
        answer = { "9.9.9" }

        assertNull(latest())
    }

    @Test
    fun `a source that does not answer in time gives no version`() {
        answer = {
            delay(5_000)
            "1.0"
        }

        assertNull(latest())
    }

    @Test
    fun `a source that is not https is never asked`() {
        assertNull(latest("http://example.com/v"))
        assertNull(latest("https://user:pw@example.com/v"))

        assertEquals(0, requests)
    }

    @Test
    fun `a version is remembered for 30 minutes and a failure for 5`() {
        answer = { "1.0" }
        assertEquals("1.0", latest())
        answer = { "2.0" }
        clock.advance(Duration.ofMinutes(29))
        assertEquals("1.0", latest())
        assertEquals(1, requests)
        clock.advance(Duration.ofMinutes(2))
        assertEquals("2.0", latest())

        status = HttpStatusCode.NotFound
        val other = "https://example.com/other"
        assertNull(latest(other))
        status = HttpStatusCode.OK
        clock.advance(Duration.ofMinutes(4))
        assertNull(latest(other))
        clock.advance(Duration.ofMinutes(2))
        assertEquals("2.0", latest(other))
    }

    @Test
    fun `the hint says latest when the reported version matches ignoring a v prefix and case`() {
        assertEquals("You run 4.2.0, the latest is 4.3.1.", VersionHint.text("4.2.0", "4.3.1"))
        assertEquals("You run v4.3.1, the latest version.", VersionHint.text("v4.3.1", "4.3.1"))
        assertEquals("You run 2.0-snapshot, the latest version.", VersionHint.text("2.0-snapshot", "2.0-SNAPSHOT"))
    }

    private companion object {
        const val SOURCE = "https://example.com/version"
    }
}
