package gg.aquatic.bot.stats

import gg.aquatic.bot.stats.source.ServerSnapshot
import gg.aquatic.bot.stats.source.ServerStatsSource
import gg.aquatic.bot.stats.source.SourceResult

/** Answers every plugin id with [answer] and records the ids it was asked about. */
class FakeServerStatsSource(var answer: SourceResult<ServerSnapshot> = SourceResult.Ok(ServerSnapshot(120, 3400))) : ServerStatsSource {
    val calls = mutableListOf<Int>()

    override suspend fun fetch(pluginId: Int): SourceResult<ServerSnapshot> {
        calls += pluginId
        return answer
    }
}
