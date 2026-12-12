package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.session.SecureTokens
import gg.aquatic.bot.panel.session.StaffSession
import gg.aquatic.bot.panel.web.Pages
import gg.aquatic.bot.panel.web.SessionGate
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException

/**
 * The only way a screen registers routes. [page] answers GET and [action] answers POST; both demand a [Permission]
 * (never null), so an open route cannot be written. Every call runs: session, then (for [action]) the Origin and CSRF
 * check, then the permission check, then the handler, then the audit of a state-changing call. Registering the same
 * method and path twice fails at install time.
 */
class PanelRouting internal constructor(
    private val route: Route,
    private val gate: SessionGate,
    private val origin: String,
    private val auditor: PanelAuditor,
    private val navigation: () -> List<NavEntry>,
) {
    private val registered = HashSet<String>()

    fun page(path: String, permission: Permission, handler: suspend StaffCall.() -> Unit) {
        claim(HttpMethod.Get, path)
        route.get(path) { process(call, permission, state = false, audited = false, recheckRoles = true, handler) }
    }

    fun action(path: String, permission: Permission, handler: suspend StaffCall.() -> Unit) {
        claim(HttpMethod.Post, path)
        route.post(path) { process(call, permission, state = true, audited = true, recheckRoles = true, handler) }
    }

    /**
     * POST that needs a session and the CSRF check but no permission and no role re-check (logout, which must work
     * while Discord is down); the handler records its own audit event.
     */
    internal fun sessionAction(path: String, handler: suspend StaffCall.() -> Unit) {
        claim(HttpMethod.Post, path)
        route.post(path) { process(call, null, state = true, audited = false, recheckRoles = false, handler) }
    }

    private fun claim(method: HttpMethod, path: String) {
        // Ktor reads "x" as "/x"; the root ("") and "/" stay two routes, the dashboard answers both.
        val normalised = if (path.isEmpty() || path.startsWith('/')) path else "/$path"
        check(registered.add("${method.value} $normalised")) { "Panel route ${method.value} $path is registered twice" }
    }

    private suspend fun process(
        call: ApplicationCall,
        permission: Permission?,
        state: Boolean,
        audited: Boolean,
        recheckRoles: Boolean,
        handler: suspend StaffCall.() -> Unit,
    ) {
        val staff = gate.resolve(call, recheckRoles) ?: return
        val path = call.request.path()
        if (state && !passesCsrf(call, staff)) {
            auditor.record(PanelAuditAction.CSRF_REJECTED, PanelAuditOutcome.DENIED, path, staff)
            call.respondText("Request rejected", status = HttpStatusCode.Forbidden)
            return
        }
        if (permission != null && permission !in staff.permissions) {
            auditor.record(PanelAuditAction.PERMISSION_DENIED, PanelAuditOutcome.DENIED, path, staff, permission.key)
            Pages.accessDenied(call, staff, navigation())
            return
        }
        try {
            StaffCall(call, staff, navigation()).handler()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Throwable) {
            if (audited) auditor.record(PanelAuditAction.ACTION, PanelAuditOutcome.FAILED, path, staff, "exception")
            throw failure
        }
        if (audited) {
            val status = call.response.status()
            val failed = status != null && status.value >= HttpStatusCode.BadRequest.value
            auditor.record(
                PanelAuditAction.ACTION,
                if (failed) PanelAuditOutcome.FAILED else PanelAuditOutcome.SUCCEEDED,
                path,
                staff,
                "status ${(status ?: HttpStatusCode.OK).value}",
            )
        }
    }

    private fun passesCsrf(call: ApplicationCall, staff: StaffSession): Boolean {
        val requestOrigin = call.request.header("Origin")
        if (requestOrigin != null && requestOrigin != origin) return false
        val token = call.request.header(CSRF_HEADER) ?: return false
        return token.length <= MAX_TOKEN_LENGTH && SecureTokens.constantTimeEquals(token, staff.csrfToken)
    }

    private companion object {
        const val CSRF_HEADER = "X-CSRF-Token"
        const val MAX_TOKEN_LENGTH = 128
    }
}
