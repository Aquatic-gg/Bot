package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.session.SecureTokens
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallFailed
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.ClosedChannelException

private val logger = LoggerFactory.getLogger("gg.aquatic.bot.panel.web.PanelErrors")

private val PEER_GONE_MESSAGES = listOf("broken pipe", "connection reset")

/**
 * Turns an unhandled failure into a 500 page showing only a random incident id; the cause goes to the log under that id.
 * A visitor who closed the connection is not a failure: it is logged at debug and nothing more is sent.
 */
val PanelErrors = createRouteScopedPlugin("PanelErrors") {
    on(CallFailed) { call, cause ->
        if (cause is CancellationException) throw cause
        if (isClientDisconnect(cause)) {
            logger.debug("Panel client disconnected: {}", cause.javaClass.simpleName)
            return@on
        }
        val incidentId = SecureTokens.newToken().take(12)
        logger.error("Panel request failed, incident {}", incidentId, cause)
        Pages.error(call, incidentId)
    }
}

internal fun isClientDisconnect(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause }.take(MAX_CAUSE_DEPTH).any {
        it is ClosedChannelException ||
            (it is IOException && PEER_GONE_MESSAGES.any { text -> it.message.orEmpty().contains(text, ignoreCase = true) })
    }

private const val MAX_CAUSE_DEPTH = 8
