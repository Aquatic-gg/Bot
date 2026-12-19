package gg.aquatic.bot.assets

/** [activeGrants] counts the live grants that open the asset: its own and the product-wide ones when it is locked. */
data class StaffAsset(val asset: Asset, val activeGrants: Long)
