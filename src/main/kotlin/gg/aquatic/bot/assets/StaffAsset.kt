package gg.aquatic.bot.assets

/** [activeGrants] counts the live grants that open the asset: its own and the product-wide ones that cover it (a staff grant, or a review grant of the asset's unlock marketplace) when it is locked. */
data class StaffAsset(val asset: Asset, val activeGrants: Long)
