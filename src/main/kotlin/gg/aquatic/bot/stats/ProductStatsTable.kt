package gg.aquatic.bot.stats

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ProductStatsTable : Table("product_stats") {
    val productId = long("product_id").references(ProductTable.id)
    val sourceRef = varchar("source_ref", 200).nullable()
    val version = varchar("version", 64).nullable()
    val mcVersions = varchar("mc_versions", 512).nullable()
    val rating = decimal("rating", 3, 2).nullable()
    val reviews = integer("reviews").nullable()
    val versionChangedAt = timestampWithTimeZone("version_changed_at").nullable()
    val marketFetchedAt = timestampWithTimeZone("market_fetched_at").nullable()
    val marketFailedAt = timestampWithTimeZone("market_failed_at").nullable()
    val marketError = varchar("market_error", 64).nullable()
    val bstatsPluginId = integer("bstats_plugin_id").nullable()
    val servers = integer("servers").nullable()
    val players = integer("players").nullable()
    val bstatsFetchedAt = timestampWithTimeZone("bstats_fetched_at").nullable()
    val bstatsFailedAt = timestampWithTimeZone("bstats_failed_at").nullable()
    val bstatsError = varchar("bstats_error", 64).nullable()
    val releaseVersion = varchar("release_version", 100).nullable()
    val releaseAt = timestampWithTimeZone("release_at").nullable()

    override val primaryKey = PrimaryKey(productId)
}
