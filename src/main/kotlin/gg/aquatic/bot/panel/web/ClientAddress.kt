package gg.aquatic.bot.panel.web

import io.ktor.server.application.ApplicationCall

/** The key a client is rate limited and audited under: the direct peer, or the proxy's last hop when the proxy is trusted. */
object ClientAddress {
    private const val MAX_LENGTH = 64

    fun of(call: ApplicationCall, trustProxy: Boolean): String {
        val peer = call.request.local.remoteAddress
        if (!trustProxy) return peer
        return rightmost(call.request.headers["X-Forwarded-For"]) ?: peer
    }

    /** The last entry of an `X-Forwarded-For` value: the one our own proxy appended, which a client cannot forge. */
    fun rightmost(header: String?): String? =
        header?.substringAfterLast(',')?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }
}
