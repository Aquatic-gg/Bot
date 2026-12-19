package gg.aquatic.bot.assets

import gg.aquatic.bot.product.Marketplace

/** The fields staff set when they create an asset; [unlockMarketplace] is required for [AssetAccess.REVIEW_LOCKED] and forbidden for [AssetAccess.OPEN]. */
data class AssetInput(
    val productId: Long,
    val title: String,
    val description: String = "",
    val version: String = "",
    val kind: AssetKind,
    val access: AssetAccess,
    val unlockMarketplace: Marketplace? = null,
) {
    init {
        require(title.isNotBlank() && title.length <= MAX_TITLE) { "title must be 1..$MAX_TITLE characters" }
        require(description.length <= MAX_DESCRIPTION) { "description must be at most $MAX_DESCRIPTION characters" }
        require(version.length <= MAX_VERSION) { "version must be at most $MAX_VERSION characters" }
        require((access == AssetAccess.REVIEW_LOCKED) == (unlockMarketplace != null)) { "a locked asset names its marketplace and an open one does not" }
    }

    companion object {
        const val MAX_TITLE = 100
        const val MAX_DESCRIPTION = 1000
        const val MAX_VERSION = 64
    }
}
