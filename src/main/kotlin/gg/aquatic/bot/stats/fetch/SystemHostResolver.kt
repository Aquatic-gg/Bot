package gg.aquatic.bot.stats.fetch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress

/** Resolves through the system resolver on the IO dispatcher, which blocks; the caller's timeout abandons a slow lookup. */
object SystemHostResolver : HostResolver {
    override suspend fun resolve(host: String): List<InetAddress> =
        withContext(Dispatchers.IO) { InetAddress.getAllByName(host).toList() }
}
