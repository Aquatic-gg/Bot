package gg.aquatic.bot.stats.fetch

import java.net.InetAddress

/** Turns a host name into every address it points at; a seam so tests need no DNS. */
fun interface HostResolver {
    /** Throws [java.net.UnknownHostException] for a name that does not resolve. */
    suspend fun resolve(host: String): List<InetAddress>
}
