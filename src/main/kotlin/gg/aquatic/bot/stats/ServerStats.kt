package gg.aquatic.bot.stats

import gg.aquatic.bot.stats.source.ServerSnapshot
import java.time.Instant

/** The last good bStats numbers of a product; like [MarketStats], a failure keeps them and another plugin id drops them. */
data class ServerStats(
    val pluginId: Int? = null,
    val servers: Int? = null,
    val players: Int? = null,
    val fetchedAt: Instant? = null,
    val failedAt: Instant? = null,
    val error: String? = null,
) {
    val lastAttemptAt: Instant? get() = listOfNotNull(fetchedAt, failedAt).maxOrNull()

    val lastAttemptFailed: Boolean get() = failedAt != null && (fetchedAt == null || failedAt >= fetchedAt)

    fun succeeded(pluginId: Int, snapshot: ServerSnapshot, at: Instant) =
        ServerStats(pluginId, snapshot.servers, snapshot.players, fetchedAt = at)

    fun failed(pluginId: Int, reason: String, at: Instant): ServerStats =
        (if (this.pluginId == pluginId) this else ServerStats(pluginId)).copy(failedAt = at, error = reason.take(MarketStats.MAX_ERROR))
}
