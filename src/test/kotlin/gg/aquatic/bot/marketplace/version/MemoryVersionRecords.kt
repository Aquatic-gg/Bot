package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/** The store's rules without a database: a failure keeps the last good value of the same resource, a rate limit writes nothing. */
class MemoryVersionRecords : VersionRecords {
    val rows = LinkedHashMap<Pair<Long, Marketplace>, MarketplaceVersion>()
    var failing = false

    /** Product ids whose writes throw, as a database that rejects one row would. */
    val unwritable = mutableSetOf<Long>()

    override suspend fun record(productId: Long, marketplace: Marketplace, resourceId: String, read: VersionRead, at: Instant): Boolean {
        check(productId !in unwritable) { "write rejected" }
        val key = productId to marketplace
        val old = rows[key]?.takeIf { it.resourceId == resourceId }
        rows[key] = when (read) {
            is VersionRead.Found -> MarketplaceVersion(productId, marketplace, resourceId, read.version, read.releasedAt, at, at, null)
            is VersionRead.Failed ->
                (old ?: MarketplaceVersion(productId, marketplace, resourceId, null, null, null, at, null)).copy(attemptedAt = at, failure = read.code)
            is VersionRead.RateLimited -> return false
        }
        return true
    }

    override suspend fun all(): List<MarketplaceVersion> {
        check(!failing) { "database down" }
        return rows.values.toList()
    }

    override suspend fun prune(live: Set<Pair<Long, Marketplace>>): Int {
        val gone = rows.keys.filter { it !in live }
        gone.forEach(rows::remove)
        return gone.size
    }
}
