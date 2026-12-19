package gg.aquatic.bot.assets

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/** A downloadable file of a product. [unlockMarketplace] is set exactly when [access] is [AssetAccess.REVIEW_LOCKED]; [file] is null until an upload completes. */
data class Asset(
    val id: Long,
    val productId: Long,
    val title: String,
    val description: String,
    val version: String,
    val kind: AssetKind,
    val access: AssetAccess,
    val unlockMarketplace: Marketplace?,
    val file: AssetFile?,
    val downloadCount: Long,
    val archivedAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val archived: Boolean get() = archivedAt != null
}
