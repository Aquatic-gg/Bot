package gg.aquatic.bot.stats.fetch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.net.InetAddress

/**
 * Resolves through the system resolver, which blocks and cannot be interrupted. The lookup therefore runs detached on
 * its own scope: a caller whose timeout fires stops waiting at once, and the lookup ends in the background.
 */
object SystemHostResolver : HostResolver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun resolve(host: String): List<InetAddress> =
        scope.async { InetAddress.getAllByName(host).toList() }.await()
}
