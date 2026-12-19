package gg.aquatic.bot.assets

import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/**
 * What a member may do with an asset. A member sees the assets of a product when they hold one of its licenses that is
 * active or expired; suspended, revoked and refunded licenses see nothing. A ban does not end a license (a license
 * suspension or blacklist only withholds its access), so [of] takes [accessBlocked] and hides the assets too. Archived
 * assets and assets without a file are never listed.
 */
object AssetPolicy {
    sealed interface Decision {
        /** Not listed and not downloadable. */
        data object Hidden : Decision

        /** Listed, but the member has no unlock grant yet; [marketplace] is where the unlocking review goes. */
        data class Locked(val marketplace: Marketplace) : Decision

        data object Downloadable : Decision
    }

    private val VISIBLE = setOf(LicenseState.ACTIVE, LicenseState.EXPIRED)

    /**
     * [licenses] are the member's, only those of the asset's product count. [hasGrant] is a live grant that covers the asset
     * (AssetGrant.covers: a review grant only reaches the assets locked to its marketplace);
     * [accessBlocked] is an active license suspension or blacklist that reaches the asset's product.
     */
    fun of(licenses: Collection<License>, asset: Asset, hasGrant: Boolean, accessBlocked: Boolean, now: Instant): Decision {
        if (accessBlocked || asset.archived || asset.file == null) return Decision.Hidden
        val sees = licenses.any { it.productId == asset.productId && LicenseState.of(it, now) in VISIBLE }
        if (!sees) return Decision.Hidden
        return when (asset.access) {
            AssetAccess.OPEN -> Decision.Downloadable
            AssetAccess.REVIEW_LOCKED -> when {
                hasGrant -> Decision.Downloadable
                else -> Decision.Locked(checkNotNull(asset.unlockMarketplace) { "A locked asset ${asset.id} names no marketplace" })
            }
        }
    }
}
