package gg.aquatic.bot.assets.grant

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/**
 * A member's unlock of review-locked assets: of one asset, or of the product's locked assets when [assetId] is null. A staff grant
 * ([marketplace] null) covers every locked asset of the product; a review grant covers only those locked to its [marketplace].
 * It holds no review, rating or marketplace buyer reference, and it outlives the review it came from.
 */
data class AssetGrant(
    val id: Long,
    val memberDiscordId: Long,
    val productId: Long,
    val assetId: Long?,
    val source: GrantSource,
    val marketplace: Marketplace?,
    val grantedAt: Instant,
    val reason: String?,
    val revokedAt: Instant?,
) {
    val revoked: Boolean get() = revokedAt != null

    /**
     * Whether this grant opens the locked asset [assetId] of [productId], which [unlockMarketplace] reserves for its reviewers.
     * A review grant opens only the assets reserved for its own marketplace; a staff grant has no marketplace and opens any.
     */
    fun covers(productId: Long, assetId: Long, unlockMarketplace: Marketplace?): Boolean =
        !revoked && this.productId == productId && (this.assetId == null || this.assetId == assetId) &&
            (marketplace == null || marketplace == unlockMarketplace)
}
