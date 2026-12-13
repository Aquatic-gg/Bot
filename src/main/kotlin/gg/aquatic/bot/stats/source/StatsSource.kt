package gg.aquatic.bot.stats.source

/** A marketplace or release feed that reports version, rating and reviews; tests replace it with a fake. */
interface StatsSource {
    fun supports(ref: SourceRef): Boolean

    /** Never throws except for cancellation; every failure is a [SourceResult.Failed]. */
    suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot>
}
