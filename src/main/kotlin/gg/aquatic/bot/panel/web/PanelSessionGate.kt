package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.auth.RedirectTarget
import gg.aquatic.bot.panel.auth.RolePermissions
import gg.aquatic.bot.panel.auth.StaffDirectory
import gg.aquatic.bot.panel.session.SessionStore
import gg.aquatic.bot.panel.session.StaffSession
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves the session cookie of a call and re-asks Discord for the member's roles once [recheckAfter] has passed
 * since the last check. A page without a session is sent to the login; an action or htmx call gets 401 with
 * `HX-Redirect`. When Discord cannot answer the re-check the call fails with 503 and the session stays (fail closed).
 */
class PanelSessionGate(
    private val store: SessionStore,
    private val directory: StaffDirectory,
    private val permissions: RolePermissions,
    private val auditor: PanelAuditor,
    private val clock: Clock,
    private val recheckAfter: Duration = ROLE_RECHECK,
    private val unavailableRetry: Duration = UNAVAILABLE_RETRY,
) : SessionGate {
    private val unavailableAt = ConcurrentHashMap<String, Instant>()

    override suspend fun resolve(call: ApplicationCall, recheckRoles: Boolean): StaffSession? {
        val cookie = PanelCookies.read(call, PanelCookies.SESSION)
        val session = cookie?.let(store::resolve)
        if (cookie == null || session == null) {
            unauthenticated(call)
            return null
        }
        if (!recheckRoles || Duration.between(session.rolesCheckedAt, clock.instant()) < recheckAfter) return session
        return recheck(call, cookie, session)
    }

    private suspend fun recheck(call: ApplicationCall, cookie: String, session: StaffSession): StaffSession? {
        if (waitingAfterOutage(session.handle)) {
            Pages.serviceUnavailable(call)
            return null
        }
        return when (val roles = directory.roles(session.userId)) {
            is MemberRoles.Member -> {
                unavailableAt.remove(session.handle)
                val granted = permissions.permissionsFor(roles.roleIds)
                if (granted.isEmpty()) end(call, cookie, session) else renew(call, cookie, roles.roleIds, granted)
            }
            MemberRoles.NotMember -> {
                unavailableAt.remove(session.handle)
                end(call, cookie, session)
            }
            MemberRoles.Unavailable -> {
                markOutage(session.handle)
                Pages.serviceUnavailable(call)
                null
            }
        }
    }

    private fun waitingAfterOutage(handle: String): Boolean {
        val failedAt = unavailableAt[handle] ?: return false
        return Duration.between(failedAt, clock.instant()) < unavailableRetry
    }

    private fun markOutage(handle: String) {
        val now = clock.instant()
        if (unavailableAt.size >= MAX_TRACKED) unavailableAt.values.removeIf { Duration.between(it, now) >= unavailableRetry }
        if (unavailableAt.size < MAX_TRACKED) unavailableAt[handle] = now
    }

    private suspend fun renew(call: ApplicationCall, cookie: String, roleIds: Set<Long>, granted: Set<Permission>): StaffSession? {
        val checkedAt = clock.instant()
        val renewed = store.update(cookie) {
            it.copy(roleIds = permissions.staffRoles(roleIds), permissions = granted, rolesCheckedAt = checkedAt)
        }
        if (renewed == null) unauthenticated(call)
        return renewed
    }

    private suspend fun end(call: ApplicationCall, cookie: String, session: StaffSession): StaffSession? {
        store.invalidate(cookie)
        auditor.record(PanelAuditAction.SESSION_ENDED, PanelAuditOutcome.DENIED, call.request.path(), session, "roles_changed")
        PanelCookies.clear(call, PanelCookies.SESSION)
        unauthenticated(call)
        return null
    }

    private suspend fun unauthenticated(call: ApplicationCall) {
        if (call.request.httpMethod == HttpMethod.Get && call.request.header("HX-Request") == null) {
            val next = RedirectTarget.sanitize(call.request.path()).encodeURLParameter()
            call.respondRedirect("/panel/login?next=$next")
        } else {
            call.response.header("HX-Redirect", "/panel/login")
            call.respondText("Sign in required", status = HttpStatusCode.Unauthorized)
        }
    }

    companion object {
        val ROLE_RECHECK: Duration = Duration.ofMinutes(5)
        val UNAVAILABLE_RETRY: Duration = Duration.ofSeconds(15)
        private const val MAX_TRACKED = 2000
    }
}
