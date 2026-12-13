package gg.aquatic.bot.stats

import gg.aquatic.bot.stats.source.MarketSnapshot
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceResult
import gg.aquatic.bot.stats.source.StatsSource

/** Answers every supported ref with [answer] and records the refs it was asked about. */
class FakeStatsSource(
    private val supported: (SourceRef) -> Boolean = { true },
    var answer: SourceResult<MarketSnapshot> = SourceResult.Ok(MarketSnapshot("1.0.0", listOf("1.21"), 4.5, 10)),
) : StatsSource {
    val calls = mutableListOf<SourceRef>()

    override fun supports(ref: SourceRef) = supported(ref)

    override suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot> {
        calls += ref
        return answer
    }
}
