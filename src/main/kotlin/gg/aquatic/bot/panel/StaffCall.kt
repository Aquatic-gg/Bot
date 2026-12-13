package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.session.StaffSession
import gg.aquatic.bot.panel.web.Layout
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import kotlinx.html.FlowContent

/** What a screen's handler works with: the call, the session that passed the checks and the page layout. */
class StaffCall internal constructor(
    val call: ApplicationCall,
    val staff: StaffSession,
    private val navigation: List<NavEntry>,
) {
    suspend fun respondPage(title: String, status: HttpStatusCode = HttpStatusCode.OK, content: FlowContent.() -> Unit) {
        call.respondHtml(status) { Layout.render(this, title, staff, navigation, content) }
    }
}
