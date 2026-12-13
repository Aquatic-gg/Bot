package gg.aquatic.bot.stats.fetch

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class GuardedFetcherTest {
    private val api = "api.example.com"
    private val other = "cdn.example.com"
    private val requests = CopyOnWriteArrayList<HttpRequestData>()
    private var now = 1_000_000L
    private val throttle = HostThrottle(minGapMillis = 0, nowMillis = { now })
    private val addresses = mutableMapOf(
        api to listOf(InetAddress.getByName("1.1.1.1")),
        other to listOf(InetAddress.getByName("8.8.8.8")),
        "internal.example.com" to listOf(InetAddress.getByName("10.0.0.5")),
        "mixed.example.com" to listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("169.254.169.254")),
    )
    private val resolver = HostResolver { host -> addresses[host] ?: throw UnknownHostException(host) }

    private fun fetcher(
        timeout: Duration = 5.seconds,
        resolver: HostResolver = this.resolver,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): GuardedFetcher {
        val engine = MockEngine { request ->
            requests += request
            handler(request)
        }
        val client = HttpClient(engine) {
            followRedirects = false
            expectSuccess = false
        }
        return GuardedFetcher(client, "AquaticBot/test", resolver, throttle, timeout, nowMillis = { now })
    }

    private fun request(url: String, maxBytes: Int = 1024, headers: Map<String, String> = emptyMap()) =
        FetchRequest(url, setOf(api, other, "internal.example.com", "mixed.example.com", "unknown.example.com"), maxBytes, headers)

    private fun MockRequestHandleScope.redirect(location: String, status: HttpStatusCode = HttpStatusCode.Found) =
        respond("", status, headersOf(HttpHeaders.Location, location))

    @Test
    fun `a good answer is returned with its body and the content type, sent with the user agent`() {
        val fetcher = fetcher { respond("""{"a":1}""", headers = headersOf(HttpHeaders.ContentType, "application/json")) }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1/thing")) }

        val ok = assertIs<FetchResult.Ok>(result)
        assertEquals(200, ok.status)
        assertContentEquals("""{"a":1}""".toByteArray(), ok.body)
        assertEquals(mapOf("content-type" to "application/json"), ok.headers)
        assertEquals("AquaticBot/test", requests.single().headers[HttpHeaders.UserAgent])
    }

    @Test
    fun `a host off the allowlist, plain http, another port and credentials never reach the network`() {
        val fetcher = fetcher { respond("x") }
        val refused = listOf(
            "https://evil.example.org/v1", "http://$api/v1", "https://$api:8443/v1", "https://user:pw@$api/v1", "ftp://$api/v1", "/v1/relative", "https://",
        )

        for (url in refused) assertIs<FetchResult.Refused>(runBlocking { fetcher.fetch(request(url)) }, url)

        assertEquals(0, requests.size)
    }

    @Test
    fun `a host that resolves to a private address, even among public ones, is not requested`() {
        val fetcher = fetcher { respond("x") }

        val internal = runBlocking { fetcher.fetch(request("https://internal.example.com/v1")) }
        val mixed = runBlocking { fetcher.fetch(request("https://mixed.example.com/v1")) }

        assertEquals(FetchResult.Refused("address not public"), internal)
        assertEquals(FetchResult.Refused("address not public"), mixed)
        assertEquals(0, requests.size)
    }

    @Test
    fun `a failing lookup is a failure value, never an exception`() {
        val fetcher = fetcher { respond("x") }

        val result = runBlocking { fetcher.fetch(request("https://unknown.example.com/v1")) }

        assertEquals(FetchResult.Failed("UnknownHostException"), result)
        assertEquals(0, requests.size)
    }

    @Test
    fun `a redirect to a host that resolves privately or is off the allowlist stops after the first request`() {
        for (target in listOf("https://internal.example.com/x", "https://evil.example.org/x", "http://$api/x", "https://$api:8443/x")) {
            requests.clear()
            val fetcher = fetcher { redirect(target) }

            val result = runBlocking { fetcher.fetch(request("https://$api/v1")) }

            assertIs<FetchResult.Refused>(result, target)
            assertEquals(1, requests.size, target)
        }
    }

    @Test
    fun `a relative redirect on an allowed host is followed and the token does not travel to another host`() {
        val fetcher = fetcher { call ->
            when (call.url.encodedPath) {
                "/old" -> redirect("/new")
                "/new" -> redirect("https://$other/final", HttpStatusCode.PermanentRedirect)
                else -> respond("done")
            }
        }

        val result = runBlocking { fetcher.fetch(request("https://$api/old", headers = mapOf("Authorization" to "Bearer secret"))) }

        assertContentEquals("done".toByteArray(), assertIs<FetchResult.Ok>(result).body)
        assertEquals(listOf("/old", "/new", "/final"), requests.map { it.url.encodedPath })
        assertEquals(listOf("Bearer secret", "Bearer secret", null), requests.map { it.headers[HttpHeaders.Authorization] })
    }

    @Test
    fun `the fourth redirect is refused`() {
        val fetcher = fetcher { redirect("https://$api/again") }

        val result = runBlocking { fetcher.fetch(request("https://$api/start")) }

        assertEquals(FetchResult.Refused("too many redirects"), result)
        assertEquals(GuardedFetcher.MAX_REDIRECTS + 1, requests.size)
    }

    @Test
    fun `a redirect without a usable location is refused`() {
        val fetcher = fetcher { respond("", HttpStatusCode.Found) }

        assertEquals(FetchResult.Refused("bad redirect"), runBlocking { fetcher.fetch(request("https://$api/v1")) })
    }

    @Test
    fun `a body over the limit is dropped whether or not the answer declares its length`() {
        val declared = fetcher { respond("small", headers = headersOf(HttpHeaders.ContentLength, "5000")) }
        val undeclared = fetcher { respond(ByteArray(3000) { 'a'.code.toByte() }) }

        assertEquals(FetchResult.TooLarge, runBlocking { declared.fetch(request("https://$api/v1", maxBytes = 1000)) })
        assertEquals(FetchResult.TooLarge, runBlocking { undeclared.fetch(request("https://$api/v1", maxBytes = 1000)) })
    }

    @Test
    fun `a body exactly at the limit is accepted`() {
        val fetcher = fetcher { respond(ByteArray(1000) { 'a'.code.toByte() }) }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1", maxBytes = 1000)) }

        assertEquals(1000, assertIs<FetchResult.Ok>(result).body.size)
    }

    @Test
    fun `a lookup that hangs ends as a timeout`() {
        val slow = HostResolver { delay(60_000); emptyList() }
        val fetcher = fetcher(timeout = 200.milliseconds, resolver = slow) { respond("x") }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1")) }

        assertEquals(FetchResult.Timeout, result)
        assertEquals(0, requests.size)
    }

    @Test
    fun `a request that hangs ends as a timeout`() {
        val fetcher = fetcher(timeout = 200.milliseconds) { delay(60_000); respond("x") }

        assertEquals(FetchResult.Timeout, runBlocking { fetcher.fetch(request("https://$api/v1")) })
    }

    @Test
    fun `a transport error is a failure value naming only the exception class`() {
        val fetcher = fetcher { throw IOException("connection reset for https://$api/v1?token=abc") }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1")) }

        assertEquals(FetchResult.Failed("IOException"), result)
    }

    @Test
    fun `a too-many-requests answer pauses the host for the literal retry-after and later fetches do not reach it`() {
        val fetcher = fetcher { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "120")) }

        val first = runBlocking { fetcher.fetch(request("https://$api/v1")) }
        val second = runBlocking { fetcher.fetch(request("https://$api/v1")) }

        assertEquals(FetchResult.Status(429, 120.seconds), first)
        assertEquals(120.seconds, throttle.pausedFor(api))
        assertEquals(FetchResult.Status(429, 120.seconds), second)
        assertEquals(1, requests.size)
        assertNull(throttle.pausedFor(other))
    }

    @Test
    fun `a retry-after beyond an hour is reported capped at an hour`() {
        val fetcher = fetcher { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "999999999")) }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1")) }

        assertEquals(FetchResult.Status(429, 3600.seconds), result)
    }

    @Test
    fun `a spent quota pauses the host until its reset, whatever the status`() {
        val reset = (now / 1000) + 300
        val fetcher = fetcher {
            respond(
                "{}",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType to listOf("application/json"), "X-RateLimit-Remaining" to listOf("0"), "X-RateLimit-Reset" to listOf("$reset")),
            )
        }

        assertIs<FetchResult.Ok>(runBlocking { fetcher.fetch(request("https://$api/v1")) })

        assertEquals(300.seconds, throttle.pausedFor(api))
    }

    @Test
    fun `an ordinary failing status is returned and does not pause the host`() {
        val fetcher = fetcher { respond("", HttpStatusCode.NotFound) }

        val result = runBlocking { fetcher.fetch(request("https://$api/v1")) }

        assertEquals(FetchResult.Status(404, null), result)
        assertNull(throttle.pausedFor(api))
    }
}
