package gg.aquatic.bot.verify

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.privacy.MemberOperations
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectRoutesTest {
    private val now = Instant.EPOCH
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val operations = MemberOperations()
    private val states = operations.connections
    private fun issue(at: Instant = now) = checkNotNull(states.issue(91, 73, at))

    @Test
    fun `only the latest live state can enter and erasure is exclusive`() = testApplication {
        var calls = 0
        val routes = ConnectRoutes(operations, clock, ApiRateGuard(clock, false, 12, 12)) { guild, member, code ->
            calls++
            assertEquals(91L, guild)
            assertEquals(73L, member)
            assertNull(operations.beginErasure(member))
            if (code == "broken") error("private")
            ConnectionResult.VERIFIED
        }
        application { routing { with(routes) { install() } } }
        suspend fun request(state: String, query: String = "code=test") =
            client.get("/oauth/builtbybit/callback?state=$state&$query")
        val bad = HttpStatusCode.BadRequest
        val expired = issue(now.minusSeconds(300))
        assertEquals(bad, request(expired).status)
        val old = issue()
        val denied = issue()
        assertEquals(bad, request(old).status)
        assertEquals(bad, request(denied, "error=access_denied").status)
        assertEquals(bad, request(denied).status)
        val erased = issue()
        checkNotNull(operations.beginErasure(73)).close()
        assertEquals(bad, request(erased).status)
        assertEquals(bad, request(issue(), "code=a&code=b").status)
        assertEquals(bad, request(issue(), "state=invalid&code=a").status)
        assertEquals(0, calls)
        val state = issue()
        val response = request(state)
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        assertEquals("no-referrer", response.headers["Referrer-Policy"])
        assertEquals(bad, request(state).status)
        val failure = request(issue(), "code=broken")
        assertEquals(bad, failure.status)
        assertFalse("private" in failure.bodyAsText())
        assertEquals(2, calls)
        repeat(2) { request("invalid") }
        val limited = request(issue())
        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
        assertEquals("60", limited.headers["Retry-After"])
        assertTrue("/verify purchase" in limited.bodyAsText())
    }
}
