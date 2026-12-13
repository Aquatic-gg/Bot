package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.panel.NavEntry
import gg.aquatic.bot.panel.PanelRouting
import gg.aquatic.bot.panel.PanelScreen
import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.session.SessionStore
import gg.aquatic.bot.panel.session.StaffSession
import io.ktor.http.HttpStatusCode
import io.ktor.server.html.respondHtmlFragment
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Lists the live panel sessions and lets staff with `sessions.manage` end any of them but their own (that is logout). */
class SessionsScreen(private val store: SessionStore, private val auditor: PanelAuditor) : PanelScreen {
    override val navigation = listOf(NavEntry("Sessions", "/panel/sessions", Permission.SESSIONS_MANAGE))

    override fun PanelRouting.install() {
        page("/sessions", Permission.SESSIONS_MANAGE) {
            respondPage("Sessions") { sessionsTable(store.list(), staff.handle) }
        }
        action("/sessions/{handle}/revoke", Permission.SESSIONS_MANAGE) {
            val handle = call.parameters["handle"]
            val target = handle?.takeIf { HANDLE.matches(it) }?.let { wanted -> store.list().firstOrNull { it.handle == wanted } }
            if (target == null || target.handle == staff.handle || !store.revoke(target.handle)) {
                call.respondText("Not found", status = HttpStatusCode.NotFound)
                return@action
            }
            auditor.record(PanelAuditAction.SESSION_REVOKED, PanelAuditOutcome.SUCCEEDED, call.request.path(), staff, "session_revoked", target.userId)
            call.respondHtmlFragment { sessionsTable(store.list(), staff.handle) }
        }
    }

    private fun FlowContent.sessionsTable(sessions: List<StaffSession>, ownHandle: String) {
        div {
            id = "sessions"
            table {
                thead {
                    tr {
                        th { +"Discord user" }
                        th { +"Signed in" }
                        th { +"Last seen" }
                        th { +"" }
                    }
                }
                tbody {
                    for (session in sessions) {
                        tr {
                            td { +session.userId.toString() }
                            td { +format(session.createdAt) }
                            td { +format(session.lastSeenAt) }
                            td {
                                if (session.handle == ownHandle) {
                                    +"this session"
                                } else {
                                    button {
                                        attributes["hx-post"] = "/panel/sessions/${session.handle}/revoke"
                                        attributes["hx-target"] = "#sessions"
                                        attributes["hx-swap"] = "outerHTML"
                                        +"Revoke"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun format(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS))

    private companion object {
        val HANDLE = Regex("[A-Za-z0-9_-]{43}")
    }
}
