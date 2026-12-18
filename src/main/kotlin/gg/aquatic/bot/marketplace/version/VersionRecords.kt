package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/** Where the latest version of each listing is kept; [MarketplaceVersionStore] is the database one. */
interface VersionRecords {
    suspend fun record(productId: Long, marketplace: Marketplace, resourceId: String, read: VersionRead, at: Instant): Boolean

    suspend fun all(): List<MarketplaceVersion>

    suspend fun prune(live: Set<Pair<Long, Marketplace>>): Int
}
