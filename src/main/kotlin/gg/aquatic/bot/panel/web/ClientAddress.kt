package gg.aquatic.bot.panel.web

import io.ktor.server.application.ApplicationCall
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * The key a client is rate limited under: the direct peer, or the proxy's last hop when the proxy is trusted. An IPv6
 * client owns a whole /64, so its key is the prefix; a host name is never resolved.
 */
object ClientAddress {
    private const val MAX_LENGTH = 64
    private const val PREFIX_BYTES = 8
    private const val IPV6_LITERAL_CHARS = "0123456789abcdefABCDEF:."

    fun of(call: ApplicationCall, trustProxy: Boolean): String =
        of(call.request.local.remoteAddress, call.request.headers["X-Forwarded-For"], trustProxy)

    fun of(peer: String, forwardedFor: String?, trustProxy: Boolean): String {
        val address = if (trustProxy) rightmost(forwardedFor) ?: peer else peer
        return key(address)
    }

    /** The last entry of an `X-Forwarded-For` value: the one our own proxy appended, which a client cannot forge. */
    fun rightmost(header: String?): String? =
        header?.substringAfterLast(',')?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }

    /** An IPv6 literal becomes its /64 prefix, an IPv4-mapped one its IPv4 form; anything else is returned as is. */
    fun key(address: String): String {
        val literal = address.substringBefore('%')
        if (':' !in literal || literal.any { it !in IPV6_LITERAL_CHARS }) return address
        // Only a literal reaches the parser (it contains ':' and hex digits), so no lookup happens.
        val parsed = try {
            InetAddress.getByName(literal)
        } catch (_: UnknownHostException) {
            return address
        }
        return when (parsed) {
            is Inet4Address -> parsed.hostAddress
            is Inet6Address -> {
                val bytes = parsed.address
                (0 until PREFIX_BYTES step 2).joinToString(":", postfix = "::/64") { i ->
                    (((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)).toString(16)
                }
            }
            else -> address
        }
    }
}
