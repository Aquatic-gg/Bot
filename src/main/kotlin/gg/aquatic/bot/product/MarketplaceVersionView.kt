package gg.aquatic.bot.product

import java.time.Instant

/**
 * The latest version of a listing as the public sees it. [url] is the listing's own page address, never an address a marketplace
 * returned; [stale] says the last good read is older than the configured age.
 */
data class MarketplaceVersionView(
    val marketplace: Marketplace,
    val version: String,
    val releasedAt: Instant?,
    val url: String,
    val checkedAt: Instant,
    val stale: Boolean,
)
