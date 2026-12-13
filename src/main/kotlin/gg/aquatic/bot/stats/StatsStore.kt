package gg.aquatic.bot.stats

/**
 * Where the last good numbers live, so a restart neither blanks them nor refetches everything. Each save writes one
 * group's columns only; tests replace the store with an in-memory one.
 */
interface StatsStore {
    suspend fun find(productId: Long): ProductStats?

    suspend fun all(): Map<Long, ProductStats>

    suspend fun saveMarket(productId: Long, market: MarketStats)

    suspend fun saveServers(productId: Long, servers: ServerStats)

    suspend fun saveRelease(productId: Long, release: ReleaseStats)
}
