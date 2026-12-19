package gg.aquatic.bot.assets

import gg.aquatic.bot.product.Marketplace

/**
 * Fields left null stay as they are. Switching to [AssetAccess.OPEN] drops the marketplace; switching to
 * [AssetAccess.REVIEW_LOCKED] needs [unlockMarketplace] unless the asset already has one.
 */
data class AssetPatch(
    val title: String? = null,
    val description: String? = null,
    val version: String? = null,
    val kind: AssetKind? = null,
    val access: AssetAccess? = null,
    val unlockMarketplace: Marketplace? = null,
) {
    init {
        require(title == null || (title.isNotBlank() && title.length <= AssetInput.MAX_TITLE)) { "title must be 1..${AssetInput.MAX_TITLE} characters" }
        require(description == null || description.length <= AssetInput.MAX_DESCRIPTION) { "description is too long" }
        require(version == null || version.length <= AssetInput.MAX_VERSION) { "version is too long" }
    }
}
