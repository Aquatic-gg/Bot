package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.session.SecureTokens
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallFailed
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("gg.aquatic.bot.panel.web.PanelErrors")

/** Turns an unhandled failure into a 500 page showing only a random incident id; the cause goes to the log under that id. */
val PanelErrors = createRouteScopedPlugin("PanelErrors") {
    on(CallFailed) { call, cause ->
        if (cause is CancellationException) throw cause
        val incidentId = SecureTokens.newToken().take(12)
        logger.error("Panel request failed, incident {}", incidentId, cause)
        Pages.error(call, incidentId)
    }
}
