package gg.aquatic.bot.panel

import gg.aquatic.bot.config.PanelConfig
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.DiscordOAuth
import gg.aquatic.bot.panel.auth.DiscordOAuthException
import gg.aquatic.bot.panel.auth.LoginRateLimiter
import gg.aquatic.bot.panel.auth.LoginStates
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.auth.RedirectTarget
import gg.aquatic.bot.panel.auth.RolePermissions
import gg.aquatic.bot.panel.auth.StaffDirectory
import gg.aquatic.bot.panel.session.SecureTokens
import gg.aquatic.bot.panel.session.SessionStore
import gg.aquatic.bot.panel.web.ClientAddress
import gg.aquatic.bot.panel.web.PanelCookies
import gg.aquatic.bot.panel.web.PanelErrors
import gg.aquatic.bot.panel.web.Pages
import gg.aquatic.bot.panel.web.SecurityHeaders
import gg.aquatic.bot.panel.web.SessionGate
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import org.slf4j.LoggerFactory

/**
 * Everything under `/panel`: the login and callback routes, logout, static files and the installed screens. Login
 * state, rate limit and redirect target are handled here; the checks of every other route live in [PanelRouting].
 */
class PanelRoutes(
    private val config: PanelConfig,
    private val oauth: DiscordOAuth,
    private val store: SessionStore,
    private val states: LoginStates,
    private val limiter: LoginRateLimiter,
    private val directory: StaffDirectory,
    private val auditor: PanelAuditor,
    private val gate: SessionGate,
    private val screens: List<PanelScreen>,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(PanelRoutes::class.java)
    private val permissions = RolePermissions(config.rolePermissions)

    override fun Route.install() {
        route("/panel") {
            install(SecurityHeaders) { hsts = config.https }
            install(PanelErrors)
            staticResources("/static", "panel/static")
            get("/login") { login(call) }
            get("/signed-out") { Pages.login(call) }
            get("/auth/callback") { callback(call) }

            val navigation = screens.flatMap { it.navigation }
            val routing = PanelRouting(this, gate, config.origin, auditor) { navigation }
            routing.sessionAction("/logout") { logout(this) }
            for (screen in screens) {
                with(screen) { routing.install() }
            }
        }
    }

    private suspend fun login(call: ApplicationCall) {
        val fetchDest = call.request.headers["Sec-Fetch-Dest"]
        if (fetchDest != null && !fetchDest.trim().equals("document", ignoreCase = true)) {
            Pages.loginRefused(call)
            return
        }
        val current = PanelCookies.read(call, PanelCookies.SESSION)
        if (current != null && store.resolve(current) != null) {
            call.respondRedirect(RedirectTarget.DEFAULT)
            return
        }
        if (!limiter.allow("login:" + ClientAddress.of(call, config.trustProxy))) {
            Pages.tooManyRequests(call)
            return
        }
        val started = states.create(RedirectTarget.sanitize(call.request.queryParameters["next"]))
        if (started == null) {
            Pages.serviceUnavailable(call)
            return
        }
        PanelCookies.set(call, PanelCookies.LOGIN, started.state, PanelCookies.LOGIN_MAX_AGE_SECONDS)
        call.respondRedirect(oauth.authorizeUrl(started.state, started.challenge))
    }

    private suspend fun callback(call: ApplicationCall) {
        if (!limiter.allow("callback:" + ClientAddress.of(call, config.trustProxy))) {
            Pages.tooManyRequests(call)
            return
        }
        val path = call.request.path()
        val loginCookie = PanelCookies.read(call, PanelCookies.LOGIN)
        val state = call.request.queryParameters["state"]
        val matches = state != null && loginCookie != null && state.length <= MAX_STATE_LENGTH &&
            SecureTokens.constantTimeEquals(state, loginCookie)
        // A callback that is not the browser's own (no or another state) must not end the login it did not start.
        val login = if (matches) {
            PanelCookies.clear(call, PanelCookies.LOGIN)
            states.consume(state.orEmpty())
        } else {
            null
        }

        if (call.request.queryParameters["error"] != null) {
            auditor.record(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED, path, detail = "cancelled")
            Pages.loginCancelled(call)
            return
        }
        val code = call.request.queryParameters["code"]
        if (login == null || code.isNullOrEmpty() || code.length > MAX_CODE_LENGTH) {
            auditor.record(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED, path, detail = "invalid_request")
            Pages.badRequest(call)
            return
        }

        val userId = try {
            oauth.userIdOf(code, login.verifier)
        } catch (failure: DiscordOAuthException) {
            logger.warn("Panel login failed at Discord: {}", failure.message)
            auditor.record(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.FAILED, path, detail = "oauth_failed")
            Pages.loginFailed(call)
            return
        }

        when (val roles = directory.roles(userId)) {
            MemberRoles.Unavailable -> {
                auditor.record(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.FAILED, path, userId, detail = "roles_unavailable")
                Pages.serviceUnavailable(call)
            }
            MemberRoles.NotMember -> deny(call, path, userId, "not_member")
            is MemberRoles.Member -> {
                val granted = permissions.permissionsFor(roles.roleIds)
                if (granted.isEmpty()) deny(call, path, userId, "no_staff_role") else grant(call, path, userId, roles, granted, login.next)
            }
        }
    }

    private suspend fun deny(call: ApplicationCall, path: String, userId: Long, reason: String) {
        auditor.record(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED, path, userId, detail = reason)
        Pages.accessDenied(call)
    }

    private suspend fun grant(
        call: ApplicationCall,
        path: String,
        userId: Long,
        roles: MemberRoles.Member,
        granted: Set<Permission>,
        next: String,
    ) {
        PanelCookies.read(call, PanelCookies.SESSION)?.let(store::invalidate)
        val staffRoles = permissions.staffRoles(roles.roleIds)
        val created = store.create(userId, staffRoles, granted)
        PanelCookies.set(call, PanelCookies.SESSION, created.cookie, PanelCookies.SESSION_MAX_AGE_SECONDS)
        auditor.record(PanelAuditAction.LOGIN, PanelAuditOutcome.SUCCEEDED, path, created.session)
        call.response.header(HttpHeaders.Location, RedirectTarget.sanitize(next))
        call.respond(HttpStatusCode.SeeOther)
    }

    private suspend fun logout(staffCall: StaffCall) {
        val call = staffCall.call
        PanelCookies.read(call, PanelCookies.SESSION)?.let(store::invalidate)
        PanelCookies.clear(call, PanelCookies.SESSION)
        auditor.record(PanelAuditAction.LOGOUT, PanelAuditOutcome.SUCCEEDED, call.request.path(), staffCall.staff)
        call.response.header("HX-Redirect", SIGNED_OUT_PATH)
        call.respondText("")
    }

    private companion object {
        // A page, not the login start: Discord would send a signed-out browser straight back in.
        const val SIGNED_OUT_PATH = "/panel/signed-out"
        const val MAX_STATE_LENGTH = 64
        const val MAX_CODE_LENGTH = 256
    }
}
