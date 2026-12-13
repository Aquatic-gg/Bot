package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.PanelTestKit.Companion.ADMIN_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.OUTSIDER_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_USER
import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.panel.web.PanelCookies
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanelLoginTest {
    private val kit = PanelTestKit()

    private fun loginCookie(state: String) = "${PanelCookies.LOGIN}=$state"

    /** Starts a login and returns the `state` the browser carries in its login cookie. */
    private suspend fun startLogin(client: HttpClient, next: String? = null): String {
        val response = kit.get(client, if (next == null) "/panel/login" else "/panel/login?next=$next")
        assertEquals(HttpStatusCode.Found, response.status)
        return assertNotNull(kit.cookieValue(response, PanelCookies.LOGIN))
    }

    @Test
    fun `login sends the browser to discord with a state bound to its cookie`() = testApplication {
        val client = kit.start(this)

        val response = kit.get(client, "/panel/login")

        assertEquals(HttpStatusCode.Found, response.status)
        val target = Url(assertNotNull(response.headers[HttpHeaders.Location]))
        assertEquals("discord.com", target.host)
        assertEquals("/oauth2/authorize", target.encodedPath)
        assertEquals("identify", target.parameters["scope"])
        assertEquals("42", target.parameters["client_id"])
        assertNull(target.parameters["prompt"])
        assertEquals("https://panel.example/panel/auth/callback", target.parameters["redirect_uri"])
        val cookie = assertNotNull(kit.setCookie(response, PanelCookies.LOGIN))
        assertEquals(target.parameters["state"], kit.cookieValue(response, PanelCookies.LOGIN))
        for (flag in listOf("Secure", "HttpOnly", "SameSite=Lax", "Path=/", "Max-Age=600")) {
            assertTrue(flag in cookie, "login cookie lacks $flag: $cookie")
        }
    }

    /** Starts a login and returns the state with the `code_challenge` Discord was sent. */
    private suspend fun startLoginWithChallenge(client: HttpClient): Pair<String, String> {
        val response = kit.get(client, "/panel/login")
        assertEquals(HttpStatusCode.Found, response.status)
        val target = Url(assertNotNull(response.headers[HttpHeaders.Location]))
        return assertNotNull(kit.cookieValue(response, PanelCookies.LOGIN)) to assertNotNull(target.parameters["code_challenge"])
    }

    @Test
    fun `a full login redeems the code with the verifier whose challenge went to discord`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE))
        val (state, challenge) = startLoginWithChallenge(client)
        assertEquals("S256", Url(assertNotNull(kit.get(client, "/panel/login").headers[HttpHeaders.Location])).parameters["code_challenge_method"])
        kit.discord.requiredChallenge = challenge

        val callback = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))

        assertEquals(HttpStatusCode.SeeOther, callback.status)
        assertNotNull(kit.cookieValue(callback, PanelCookies.SESSION))
        assertNotNull(kit.discord.lastTokenForm.get()?.get("code_verifier"))
    }

    @Test
    fun `a token exchange whose verifier does not match fails without a session`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE))
        val state = startLogin(client)
        kit.discord.requiredChallenge = "not-the-challenge"

        val callback = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))

        assertEquals(HttpStatusCode.BadGateway, callback.status)
        assertNull(kit.setCookie(callback, PanelCookies.SESSION))
        assertEquals(0, kit.discord.meCalls.get())
    }

    @Test
    fun `a cross-site non-document login is refused before the limiter`() = testApplication {
        val client = kit.start(this)

        val refused = (1..11).map { client.get("/panel/login") { header("Sec-Fetch-Dest", "iframe") } }

        for (response in refused) {
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertNull(kit.setCookie(response, PanelCookies.LOGIN))
        }
        assertTrue(kit.audit.of(PanelAuditAction.LOGIN_DENIED).isEmpty())
        val document = client.get("/panel/login") { header("Sec-Fetch-Dest", " Document ") }
        assertEquals(HttpStatusCode.Found, document.status)
        assertNotNull(kit.cookieValue(document, PanelCookies.LOGIN))
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel/login").status)
    }

    @Test
    fun `a staff member gets a hardened session cookie that opens the dashboard`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE, OUTSIDER_ROLE))
        val state = startLogin(client)

        val callback = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))

        assertEquals(HttpStatusCode.SeeOther, callback.status)
        assertEquals("/panel", callback.headers[HttpHeaders.Location])
        val cookie = assertNotNull(kit.setCookie(callback, PanelCookies.SESSION))
        for (flag in listOf("Secure", "HttpOnly", "SameSite=Lax", "Path=/", "Max-Age=28800")) {
            assertTrue(flag in cookie, "session cookie lacks $flag: $cookie")
        }
        assertTrue("Max-Age=0" in assertNotNull(kit.setCookie(callback, PanelCookies.LOGIN)))
        val dashboard = kit.get(client, "/panel", PanelTestKit.sessionCookie(assertNotNull(kit.cookieValue(callback, PanelCookies.SESSION))))
        assertEquals(HttpStatusCode.OK, dashboard.status)
        val login = kit.audit.of(PanelAuditAction.LOGIN).single()
        assertEquals(STAFF_USER, login.actorId)
        assertEquals(setOf(STAFF_ROLE), login.roleIds)
        assertEquals(PanelAuditOutcome.SUCCEEDED, login.outcome)
        assertEquals(1, kit.discord.tokenCalls.get())
    }

    @Test
    fun `the page the visitor asked for is where login ends and an outside path is not`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(ADMIN_ROLE))

        val sessions = startLogin(client, "/panel/sessions")
        val toSessions = kit.get(client, "/panel/auth/callback?state=$sessions&code=abc", loginCookie(sessions))
        val outside = startLogin(client, "//evil.example")
        val toOutside = kit.get(client, "/panel/auth/callback?state=$outside&code=abc", loginCookie(outside))

        assertEquals("/panel/sessions", toSessions.headers[HttpHeaders.Location])
        assertEquals("/panel", toOutside.headers[HttpHeaders.Location])
    }

    @Test
    fun `a member without a mapped role and a non-member see the same refusal and get no session`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(OUTSIDER_ROLE))
        val first = startLogin(client)
        val noRole = kit.get(client, "/panel/auth/callback?state=$first&code=abc", loginCookie(first))
        kit.members.remove(STAFF_USER)
        val second = startLogin(client)
        val notMember = kit.get(client, "/panel/auth/callback?state=$second&code=abc", loginCookie(second))

        assertEquals(HttpStatusCode.Forbidden, noRole.status)
        assertEquals(HttpStatusCode.Forbidden, notMember.status)
        assertNull(kit.setCookie(noRole, PanelCookies.SESSION))
        assertNull(kit.setCookie(notMember, PanelCookies.SESSION))
        assertEquals(noRole.bodyAsText(), notMember.bodyAsText())
        assertEquals(listOf("no_staff_role", "not_member"), kit.audit.of(PanelAuditAction.LOGIN_DENIED).map { it.detail })
        assertTrue(kit.audit.of(PanelAuditAction.LOGIN).isEmpty())
    }

    @Test
    fun `a roles lookup that cannot answer is a 503 and no session`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Unavailable
        val state = startLogin(client)

        val callback = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))

        assertEquals(HttpStatusCode.ServiceUnavailable, callback.status)
        assertNull(kit.setCookie(callback, PanelCookies.SESSION))
    }

    @Test
    fun `a callback with a missing, wrong or used state never reaches discord`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE))
        val state = startLogin(client)
        val other = startLogin(client)

        val noCookie = kit.get(client, "/panel/auth/callback?state=$state&code=abc")
        val mismatch = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(other + "x"))
        val unknown = kit.get(client, "/panel/auth/callback?state=forged&code=abc", loginCookie("forged"))

        for (response in listOf(noCookie, mismatch, unknown)) assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, kit.discord.tokenCalls.get())

        val first = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))
        val replay = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))
        assertEquals(HttpStatusCode.SeeOther, first.status)
        assertEquals(HttpStatusCode.BadRequest, replay.status)
        assertEquals(1, kit.discord.tokenCalls.get())
    }

    @Test
    fun `a callback that is not the browser's own leaves its pending login alone`() = testApplication {
        val client = kit.start(this)
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE))
        val state = startLogin(client)
        val other = startLogin(client)

        val foreignError = kit.get(client, "/panel/auth/callback?error=access_denied&state=$other", loginCookie(state))
        val bareError = kit.get(client, "/panel/auth/callback?error=access_denied", loginCookie(state))
        val foreignCode = kit.get(client, "/panel/auth/callback?state=$other&code=abc", loginCookie(state))

        for (response in listOf(foreignError, bareError, foreignCode)) assertNull(kit.setCookie(response, PanelCookies.LOGIN))
        assertEquals(HttpStatusCode.BadRequest, foreignCode.status)
        val own = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))
        assertEquals(HttpStatusCode.SeeOther, own.status)
    }

    @Test
    fun `a failing token exchange ends in a refusal without a session`() = testApplication {
        val client = kit.start(this)
        kit.discord.tokenStatus = HttpStatusCode.BadRequest
        val state = startLogin(client)

        val callback = kit.get(client, "/panel/auth/callback?state=$state&code=abc", loginCookie(state))

        assertNull(kit.setCookie(callback, PanelCookies.SESSION))
        assertTrue(callback.status.value >= 400)
        assertEquals(0, kit.discord.meCalls.get())
        val denied = kit.audit.of(PanelAuditAction.LOGIN_DENIED).single()
        assertEquals(PanelAuditOutcome.FAILED, denied.outcome)
        assertEquals("oauth_failed", denied.detail)
    }

    @Test
    fun `logging in while holding a session retires the old cookie`() = testApplication {
        val client = kit.start(this)
        val old = kit.loggedIn()
        val state = startLogin(client)

        val callback = kit.get(
            client,
            "/panel/auth/callback?state=$state&code=abc",
            "${PanelTestKit.sessionCookie(old.cookie)}; ${loginCookie(state)}",
        )

        assertEquals(HttpStatusCode.SeeOther, callback.status)
        val fresh = assertNotNull(kit.cookieValue(callback, PanelCookies.SESSION))
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", PanelTestKit.sessionCookie(old.cookie)).status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", PanelTestKit.sessionCookie(fresh)).status)
    }

    @Test
    fun `an eleventh login in a minute from one address is refused`() = testApplication {
        val client = kit.start(this)

        val statuses = (1..11).map { kit.get(client, "/panel/login").status }

        assertEquals(List(10) { HttpStatusCode.Found } + HttpStatusCode.TooManyRequests, statuses)
    }

    @Test
    fun `a normal login does not count twice against the limit`() = testApplication {
        val client = kit.start(this)

        val outcomes = (1..10).map {
            val state = startLogin(client)
            kit.get(client, "/panel/auth/callback?error=access_denied&state=$state", loginCookie(state)).status
        }

        assertTrue(outcomes.none { it == HttpStatusCode.TooManyRequests }, "callbacks were limited: $outcomes")
        assertEquals(HttpStatusCode.TooManyRequests, kit.get(client, "/panel/login").status)
        assertEquals(HttpStatusCode.TooManyRequests, kit.get(client, "/panel/auth/callback?error=x").status)
    }
}
