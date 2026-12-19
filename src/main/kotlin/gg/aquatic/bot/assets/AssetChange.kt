package gg.aquatic.bot.assets

sealed interface AssetChange {
    data class Changed(val asset: Asset) : AssetChange

    /** The write found nothing to change; no audit entry was recorded. */
    data class Unchanged(val asset: Asset) : AssetChange

    data object Missing : AssetChange

    /** The patch would leave a locked asset without a marketplace or an open one with one. */
    data object Inconsistent : AssetChange
}
