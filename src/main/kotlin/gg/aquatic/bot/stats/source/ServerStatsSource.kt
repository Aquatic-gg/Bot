package gg.aquatic.bot.stats.source

/** Where server and player counts come from (bStats); tests replace it with a fake. */
interface ServerStatsSource {
    /** Never throws except for cancellation; every failure is a [SourceResult.Failed]. */
    suspend fun fetch(pluginId: Int): SourceResult<ServerSnapshot>
}
