package gg.aquatic.bot.panel

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.panel.PanelTestKit.Companion.ADMIN_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.OUTSIDER_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_ROLE
import gg.aquatic.bot.panel.PanelTestKit.Companion.STAFF_USER
import gg.aquatic.bot.panel.PanelTestKit.Companion.sessionCookie
import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.screen.SessionsScreen
import gg.aquatic.bot.panel.web.PanelCookies
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ClosedWriteChannelException
import kotlinx.html.p
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.ClosedChannelException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanelAccessTest {
    private val kit = PanelTestKit()
    private val other = 456L

    @Test
    fun `a page without a session goes to the login and remembers where it was`() = testApplication {
        val client = kit.start(this)

        val page = kit.get(client, "/panel/sessions")
        val htmx = kit.get(client, "/panel/sessions", htmx = true)

        assertEquals(HttpStatusCode.Found, page.status)
        assertEquals("/panel/login?next=%2Fpanel%2Fsessions", page.headers[HttpHeaders.Location])
        assertEquals(HttpStatusCode.Unauthorized, htmx.status)
        assertEquals("/panel/login", htmx.headers["HX-Redirect"])
    }

    @Test
    fun `the dashboard answers with and without the trailing slash`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn(roleIds = setOf(STAFF_ROLE))

        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel/", sessionCookie(session.cookie)).status)
    }

    @Test
    fun `a screen needs its own permission`() = testApplication {
        val client = kit.start(this)
        val dashboardOnly = kit.loggedIn(roleIds = setOf(STAFF_ROLE))
        val admin = kit.loggedIn(userId = other, roleIds = setOf(ADMIN_ROLE))

        val denied = kit.get(client, "/panel/sessions", sessionCookie(dashboardOnly.cookie))
        val allowed = kit.get(client, "/panel/sessions", sessionCookie(admin.cookie))

        assertEquals(HttpStatusCode.Forbidden, denied.status)
        assertEquals(HttpStatusCode.OK, allowed.status)
        val event = kit.audit.of(PanelAuditAction.PERMISSION_DENIED).single()
        assertEquals(STAFF_USER, event.actorId)
        assertEquals("sessions.manage", event.detail)
    }

    @Test
    fun `a state-changing request without the right token or origin changes nothing`() = testApplication {
        val client = kit.start(this)
        val admin = kit.loggedIn()
        val victim = kit.loggedIn(userId = other, roleIds = setOf(STAFF_ROLE))
        val path = "/panel/sessions/${victim.session.handle}/revoke"

        val noToken = kit.post(client, path, admin, csrf = null)
        val wrongToken = kit.post(client, path, admin, csrf = "not-the-token")
        val foreignOrigin = kit.post(client, path, admin, origin = "https://evil.example")

        for (response in listOf(noToken, wrongToken, foreignOrigin)) assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(victim.cookie)).status)
        assertEquals(3, kit.audit.of(PanelAuditAction.CSRF_REJECTED).size)
        assertTrue(kit.audit.of(PanelAuditAction.SESSION_REVOKED).isEmpty())
    }

    @Test
    fun `revoking another session ends it and is audited`() = testApplication {
        val client = kit.start(this)
        val admin = kit.loggedIn()
        val victim = kit.loggedIn(userId = other, roleIds = setOf(STAFF_ROLE))
        val path = "/panel/sessions/${victim.session.handle}/revoke"

        val response = kit.post(client, path, admin, origin = "https://panel.example")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(victim.cookie)).status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(admin.cookie)).status)
        val revoked = kit.audit.of(PanelAuditAction.SESSION_REVOKED).single()
        assertEquals(STAFF_USER, revoked.actorId)
        assertEquals(other, revoked.subjectId)
        assertEquals("session_revoked", revoked.detail)
        assertTrue(revoked.detail.none(Char::isDigit), "the target's Discord id must not travel in the free text")
        assertEquals(path, revoked.path)
        val action = kit.audit.of(PanelAuditAction.ACTION).single()
        assertEquals(PanelAuditOutcome.SUCCEEDED, action.outcome)
    }

    @Test
    fun `revoking your own, an unknown or a malformed handle is a 404`() = testApplication {
        val client = kit.start(this)
        val admin = kit.loggedIn()

        val own = kit.post(client, "/panel/sessions/${admin.session.handle}/revoke", admin)
        val unknown = kit.post(client, "/panel/sessions/${"A".repeat(43)}/revoke", admin)
        val malformed = kit.post(client, "/panel/sessions/short/revoke", admin)

        for (response in listOf(own, unknown, malformed)) assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(admin.cookie)).status)
    }

    @Test
    fun `logout ends the session and clears the cookie`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn(roleIds = setOf(STAFF_ROLE))

        val rejected = kit.post(client, "/panel/logout", session, csrf = null)
        val response = kit.post(client, "/panel/logout", session)

        assertEquals(HttpStatusCode.Forbidden, rejected.status)
        assertEquals(HttpStatusCode.OK, response.status)
        val target = assertNotNull(response.headers["HX-Redirect"])
        assertEquals("/panel/signed-out", target)
        assertTrue("Max-Age=0" in assertNotNull(kit.setCookie(response, PanelCookies.SESSION)))
        val landing = kit.get(client, target)
        assertEquals(HttpStatusCode.OK, landing.status)
        assertNull(landing.headers[HttpHeaders.Location])
        assertContains(landing.bodyAsText(), "href=\"/panel/login\"")
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
        assertEquals(1, kit.audit.of(PanelAuditAction.LOGOUT).size)
    }

    @Test
    fun `a session idle for 31 minutes is sent back to the login`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()

        kit.clock.advance(Duration.ofMinutes(31))

        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
    }

    @Test
    fun `losing every staff role ends the session within the re-check window`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(OUTSIDER_ROLE))

        kit.clock.advance(Duration.ofMinutes(4))
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
        kit.clock.advance(Duration.ofMinutes(2))
        val ended = kit.get(client, "/panel", sessionCookie(session.cookie))

        assertEquals(HttpStatusCode.Found, ended.status)
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
        val event = kit.audit.of(PanelAuditAction.SESSION_ENDED).single()
        assertEquals("roles_changed", event.detail)
        assertEquals(STAFF_USER, event.actorId)
    }

    @Test
    fun `leaving the guild ends the session`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()
        kit.members.remove(STAFF_USER)

        kit.clock.advance(Duration.ofMinutes(6))

        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
    }

    @Test
    fun `a downgrade at the re-check takes effect on the next request`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(STAFF_ROLE))

        kit.clock.advance(Duration.ofMinutes(6))

        assertEquals(HttpStatusCode.Forbidden, kit.get(client, "/panel/sessions", sessionCookie(session.cookie)).status)
        assertEquals(HttpStatusCode.OK, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
    }

    @Test
    fun `a discord outage at the re-check is a 503 that keeps the session and is retried at most every 15 seconds`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()
        val cookies = sessionCookie(session.cookie)
        kit.members[STAFF_USER] = MemberRoles.Unavailable

        kit.clock.advance(Duration.ofMinutes(6))
        val first = kit.get(client, "/panel", cookies)
        val callsAfterFirst = kit.directoryCalls.get()
        kit.clock.advance(Duration.ofSeconds(10))
        val second = kit.get(client, "/panel", cookies)
        val callsAfterSecond = kit.directoryCalls.get()
        kit.clock.advance(Duration.ofSeconds(6))
        kit.members[STAFF_USER] = MemberRoles.Member(setOf(ADMIN_ROLE))
        val third = kit.get(client, "/panel", cookies)

        assertEquals(HttpStatusCode.ServiceUnavailable, first.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, second.status)
        assertEquals(callsAfterFirst, callsAfterSecond, "no Discord call inside the 15 s pause")
        assertEquals(callsAfterFirst + 1, kit.directoryCalls.get())
        assertEquals(HttpStatusCode.OK, third.status)
        assertTrue(kit.audit.of(PanelAuditAction.SESSION_ENDED).isEmpty())
    }

    @Test
    fun `logout works during a discord outage and the old cookie is dead afterwards`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()
        kit.members[STAFF_USER] = MemberRoles.Unavailable
        kit.clock.advance(Duration.ofMinutes(6))

        val callsBefore = kit.directoryCalls.get()
        val response = kit.post(client, "/panel/logout", session)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("/panel/signed-out", response.headers["HX-Redirect"])
        assertEquals(callsBefore, kit.directoryCalls.get(), "logout does not ask Discord")
        assertEquals(HttpStatusCode.Found, kit.get(client, "/panel", sessionCookie(session.cookie)).status)
        assertEquals(1, kit.audit.of(PanelAuditAction.LOGOUT).size)
    }

    @Test
    fun `a client disconnect, however wrapped, is not an error and any other failure is an incident`() = testApplication {
        val disconnects = mapOf(
            "/gone-plain" to { ClosedChannelException() },
            "/gone-write" to { ClosedWriteChannelException(null) },
            "/gone-wrapped" to { IllegalStateException("response failed", ClosedWriteChannelException(null)) },
            "/gone-deep" to {
                RuntimeException("outer", IllegalStateException("middle", ClosedChannelException()))
            },
        )
        val incidents = mapOf(
            "/boom" to { IllegalStateException("real failure") },
            "/db" to { IllegalStateException("query failed", IOException("Connection reset")) },
        )
        val kit = PanelTestKit { _, _ ->
            listOf(
                PanelScreen {
                    (disconnects + incidents).forEach { (path, failure) ->
                        page(path, Permission.DASHBOARD_VIEW) { throw failure() }
                    }
                },
            )
        }
        val client = kit.start(this)
        val session = kit.loggedIn()
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val panelLogger = LoggerFactory.getLogger("gg.aquatic.bot.panel.web.PanelErrors") as Logger
        panelLogger.addAppender(appender)
        try {
            for (path in disconnects.keys) {
                val gone = runCatching { kit.get(client, "/panel$path", sessionCookie(session.cookie)) }
                assertTrue(appender.list.none { it.level == Level.ERROR }, "$path is not logged as an error")
                assertFalse("incident id" in gone.getOrNull()?.bodyAsText().orEmpty(), "$path sends no error page")
            }

            var errors = 0
            for (path in incidents.keys) {
                val response = kit.get(client, "/panel$path", sessionCookie(session.cookie))
                assertEquals(HttpStatusCode.InternalServerError, response.status, path)
                assertContains(response.bodyAsText(), "incident")
                errors++
                assertEquals(errors, appender.list.count { it.level == Level.ERROR }, path)
            }
        } finally {
            panelLogger.detachAppender(appender)
        }
    }

    @Test
    fun `panel responses carry the security headers and https adds hsts`() = testApplication {
        val client = kit.start(this)
        val session = kit.loggedIn()

        val page = kit.get(client, "/panel", sessionCookie(session.cookie))
        val login = kit.get(client, "/panel/login")

        for (response in listOf(page, login)) {
            val csp = assertNotNull(response.headers["Content-Security-Policy"])
            assertContains(csp, "frame-ancestors 'none'")
            assertContains(csp, "script-src 'self'")
            assertFalse("unsafe-inline" in csp)
            assertEquals("nosniff", response.headers["X-Content-Type-Options"])
            assertEquals("no-referrer", response.headers["Referrer-Policy"])
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals("max-age=31536000", response.headers[HttpHeaders.StrictTransportSecurity])
        }
    }

    @Test
    fun `a plain http base url sends no hsts`() = testApplication {
        val http = PanelTestKit(PanelTestKit.configFor("http://localhost:8080"))
        val client = http.start(this)

        val response = http.get(client, "/panel/login")

        assertNull(response.headers[HttpHeaders.StrictTransportSecurity])
        assertNotNull(response.headers["Content-Security-Policy"])
    }

    @Test
    fun `the htmx script and stylesheet are served without a session`() = testApplication {
        val client = kit.start(this)

        val script = kit.get(client, "/panel/static/htmx.min.js")
        val css = kit.get(client, "/panel/static/panel.css")

        assertEquals(HttpStatusCode.OK, script.status)
        assertContains(script.bodyAsText(), "htmx")
        assertEquals("nosniff", script.headers["X-Content-Type-Options"])
        assertEquals(HttpStatusCode.OK, css.status)
    }

    @Test
    fun `a failing handler gives an error page with an incident id and no cause`() = testApplication {
        val failing = PanelTestKit { store, auditor ->
            listOf(
                PanelScreen {
                    page("/boom", Permission.DASHBOARD_VIEW) {
                        error("db password=hunter2")
                    }
                    page("/ok", Permission.DASHBOARD_VIEW) {
                        respondPage("Ok") { p { +"fine" } }
                    }
                },
            ) + SessionsScreen(store, auditor)
        }
        val client = failing.start(this)
        val session = failing.loggedIn()

        val response = failing.get(client, "/panel/boom", sessionCookie(session.cookie))

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        val body = response.bodyAsText()
        assertFalse("hunter2" in body)
        assertFalse("IllegalStateException" in body)
        assertContains(assertNotNull(response.headers["Content-Security-Policy"]), "frame-ancestors 'none'")
        assertEquals(HttpStatusCode.OK, failing.get(client, "/panel/ok", sessionCookie(session.cookie)).status)
    }
}
