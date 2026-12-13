package gg.aquatic.bot.stats

/** [StatsStore] in memory; like the database one, each save replaces one group only. */
class InMemoryStatsStore : StatsStore {
    private val rows = mutableMapOf<Long, ProductStats>()

    override suspend fun find(productId: Long): ProductStats? = rows[productId]

    override suspend fun all(): Map<Long, ProductStats> = rows.toMap()

    override suspend fun saveMarket(productId: Long, market: MarketStats) {
        rows[productId] = (rows[productId] ?: ProductStats(productId)).copy(market = market)
    }

    override suspend fun saveServers(productId: Long, servers: ServerStats) {
        rows[productId] = (rows[productId] ?: ProductStats(productId)).copy(servers = servers)
    }

    override suspend fun saveRelease(productId: Long, release: ReleaseStats) {
        rows[productId] = (rows[productId] ?: ProductStats(productId)).copy(release = release)
    }
}
