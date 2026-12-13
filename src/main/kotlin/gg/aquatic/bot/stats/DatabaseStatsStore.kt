package gg.aquatic.bot.stats

import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * [StatsStore] in the product_stats table. An upsert names the columns of one group only, so saving the marketplace
 * numbers never touches the bStats or release columns and the other way round; the row is created by whichever group
 * is saved first.
 */
class DatabaseStatsStore(private val database: Database) : StatsStore {
    override suspend fun find(productId: Long): ProductStats? = database.transaction {
        ProductStatsTable.selectAll().where { ProductStatsTable.productId eq productId }.singleOrNull()?.toStats()
    }

    override suspend fun all(): Map<Long, ProductStats> = database.transaction {
        ProductStatsTable.selectAll().map { it.toStats() }.associateBy { it.productId }
    }

    override suspend fun saveMarket(productId: Long, market: MarketStats) {
        database.transaction {
            ProductStatsTable.upsert(ProductStatsTable.productId) {
                it[ProductStatsTable.productId] = productId
                it[sourceRef] = market.sourceRef
                it[version] = market.version
                it[mcVersions] = market.mcVersions.joinToString(SEPARATOR).ifEmpty { null }
                it[rating] = market.rating?.let { value -> BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP) }
                it[reviews] = market.reviews
                it[versionChangedAt] = market.versionChangedAt?.toOffset()
                it[marketFetchedAt] = market.fetchedAt?.toOffset()
                it[marketFailedAt] = market.failedAt?.toOffset()
                it[marketError] = market.error
            }
        }
    }

    override suspend fun saveServers(productId: Long, servers: ServerStats) {
        database.transaction {
            ProductStatsTable.upsert(ProductStatsTable.productId) {
                it[ProductStatsTable.productId] = productId
                it[bstatsPluginId] = servers.pluginId
                it[ProductStatsTable.servers] = servers.servers
                it[players] = servers.players
                it[bstatsFetchedAt] = servers.fetchedAt?.toOffset()
                it[bstatsFailedAt] = servers.failedAt?.toOffset()
                it[bstatsError] = servers.error
            }
        }
    }

    override suspend fun saveRelease(productId: Long, release: ReleaseStats) {
        database.transaction {
            ProductStatsTable.upsert(ProductStatsTable.productId) {
                it[ProductStatsTable.productId] = productId
                it[releaseVersion] = release.version
                it[releaseAt] = release.at.toOffset()
            }
        }
    }

    private fun ResultRow.toStats() = ProductStats(
        productId = this[ProductStatsTable.productId],
        market = MarketStats(
            sourceRef = this[ProductStatsTable.sourceRef],
            version = this[ProductStatsTable.version],
            mcVersions = this[ProductStatsTable.mcVersions]?.split(SEPARATOR).orEmpty().filter { it.isNotEmpty() },
            rating = this[ProductStatsTable.rating]?.toDouble(),
            reviews = this[ProductStatsTable.reviews],
            versionChangedAt = this[ProductStatsTable.versionChangedAt]?.toInstant(),
            fetchedAt = this[ProductStatsTable.marketFetchedAt]?.toInstant(),
            failedAt = this[ProductStatsTable.marketFailedAt]?.toInstant(),
            error = this[ProductStatsTable.marketError],
        ),
        servers = ServerStats(
            pluginId = this[ProductStatsTable.bstatsPluginId],
            servers = this[ProductStatsTable.servers],
            players = this[ProductStatsTable.players],
            fetchedAt = this[ProductStatsTable.bstatsFetchedAt]?.toInstant(),
            failedAt = this[ProductStatsTable.bstatsFailedAt]?.toInstant(),
            error = this[ProductStatsTable.bstatsError],
        ),
        release = this[ProductStatsTable.releaseVersion]?.let { version ->
            this[ProductStatsTable.releaseAt]?.let { at -> ReleaseStats(version, at.toInstant()) }
        },
    )

    private fun Instant.toOffset(): OffsetDateTime = atOffset(ZoneOffset.UTC)

    private companion object {
        const val SEPARATOR = ","
    }
}
