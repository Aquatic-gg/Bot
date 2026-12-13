package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import kotlinx.serialization.json.JsonElement

/**
 * Server and player counts from the bStats charts of a plugin. Each chart answers with `[[timestamp, value], ...]`;
 * the newest point is asked for and the last pair read.
 */
class BStatsSource(private val fetcher: Fetcher) : ServerStatsSource {
    override suspend fun fetch(pluginId: Int): SourceResult<ServerSnapshot> {
        val servers = when (val result = chart(pluginId, "servers")) {
            is SourceResult.Ok -> result.value
            is SourceResult.Unavailable -> return result
            is SourceResult.Failed -> return result
        }
        val players = when (val result = chart(pluginId, "players")) {
            is SourceResult.Ok -> result.value
            is SourceResult.Unavailable -> return result
            is SourceResult.Failed -> return result
        }
        return SourceResult.Ok(ServerSnapshot(servers, players))
    }

    private suspend fun chart(pluginId: Int, name: String): SourceResult<Int> {
        val url = "https://$HOST/api/v1/plugins/$pluginId/charts/$name/data?maxElements=1"
        val ok = when (val result = fetcher.fetch(FetchRequest(url, HOSTS, MAX_BYTES))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val points = JsonFields.array(JsonFields.parse(ok.body)) ?: return FetchFailures.MALFORMED
        if (points.isEmpty()) return SourceResult.Unavailable("no $name data")
        return JsonFields.count(value(points.last()))?.let { SourceResult.Ok(it) } ?: FetchFailures.MALFORMED
    }

    private fun value(point: JsonElement): JsonElement? = JsonFields.array(point)?.takeIf { it.size == 2 }?.get(1)

    private companion object {
        const val HOST = "bstats.org"
        const val MAX_BYTES = 64 * 1024
        val HOSTS = setOf(HOST)
    }
}
