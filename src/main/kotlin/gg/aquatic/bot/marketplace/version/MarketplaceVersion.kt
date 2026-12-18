package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/**
 * The stored state of one listing. [version] and [checkedAt] are the last good read (null before the first one); [attemptedAt] and
 * [failure] describe the latest try. [resourceId] is the listing resource the value was read for.
 */
data class MarketplaceVersion(
    val productId: Long,
    val marketplace: Marketplace,
    val resourceId: String,
    val version: String?,
    val releasedAt: Instant?,
    val checkedAt: Instant?,
    val attemptedAt: Instant,
    val failure: String?,
)
