package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.NavEntry
import gg.aquatic.bot.panel.session.StaffSession
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.response.header
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.p

/** Pages outside any screen. Every wording is fixed: nothing from a request, an exception or Discord reaches a body. */
object Pages {
    suspend fun login(call: ApplicationCall) =
        show(call, HttpStatusCode.OK, "Sign in") {
            p { +"The panel is for staff. Sign in with your Discord account." }
            p { a(href = "/panel/login") { +"Sign in with Discord" } }
        }

    /** Same wording for a user who is not in the guild and one without a staff role. */
    suspend fun accessDenied(call: ApplicationCall, staff: StaffSession? = null, navigation: List<NavEntry> = emptyList()) =
        show(call, HttpStatusCode.Forbidden, "Access denied", staff, navigation) {
            p { +"You do not have access to this." }
        }

    suspend fun loginCancelled(call: ApplicationCall) =
        show(call, HttpStatusCode.Forbidden, "Sign-in cancelled") {
            p { +"The sign-in was cancelled." }
            p { a(href = "/panel/login") { +"Try again" } }
        }

    suspend fun loginFailed(call: ApplicationCall) =
        show(call, HttpStatusCode.BadGateway, "Sign-in failed") {
            p { +"Discord did not complete the sign-in. Try again in a moment." }
            p { a(href = "/panel/login") { +"Try again" } }
        }

    suspend fun badRequest(call: ApplicationCall) =
        show(call, HttpStatusCode.BadRequest, "Invalid request") {
            p { +"This sign-in link is not valid or has expired." }
            p { a(href = "/panel/login") { +"Start again" } }
        }

    suspend fun loginRefused(call: ApplicationCall) =
        show(call, HttpStatusCode.Forbidden, "Sign-in refused") {
            p { +"The sign-in must be opened from the panel's own page." }
            p { a(href = "/panel/login") { +"Open the sign-in page" } }
        }

    suspend fun notFound(call: ApplicationCall) =
        show(call, HttpStatusCode.NotFound, "Not found") {
            p { +"There is nothing at this address." }
        }

    suspend fun serviceUnavailable(call: ApplicationCall) =
        show(call, HttpStatusCode.ServiceUnavailable, "Service unavailable") {
            p { +"The panel cannot check your access right now. Try again in a moment." }
        }

    suspend fun tooManyRequests(call: ApplicationCall) {
        call.response.header(HttpHeaders.RetryAfter, "60")
        show(call, HttpStatusCode.TooManyRequests, "Too many requests") {
            p { +"Too many sign-in attempts. Wait a minute and try again." }
        }
    }

    suspend fun error(call: ApplicationCall, incidentId: String) =
        show(call, HttpStatusCode.InternalServerError, "Something went wrong") {
            p { +"The request failed. Quote this incident id when you report it: $incidentId" }
        }

    private suspend fun show(
        call: ApplicationCall,
        status: HttpStatusCode,
        title: String,
        staff: StaffSession? = null,
        navigation: List<NavEntry> = emptyList(),
        content: FlowContent.() -> Unit,
    ) {
        call.respondHtml(status) { Layout.render(this, title, staff, navigation, content) }
    }
}
