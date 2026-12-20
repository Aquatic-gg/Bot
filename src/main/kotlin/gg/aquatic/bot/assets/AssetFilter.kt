package gg.aquatic.bot.assets

/** [archived], [kind] and [access] null list all; [before] is the id of the last asset of the previous page, assets are listed newest first; [assetId] picks one asset. */
data class AssetFilter(
    val productId: Long? = null,
    val archived: Boolean? = null,
    val before: Long? = null,
    val limit: Int = MAX_LIMIT,
    val assetId: Long? = null,
    val kind: AssetKind? = null,
    val access: AssetAccess? = null,
) {
    init {
        require(limit in 1..MAX_LIMIT) { "limit must be 1..$MAX_LIMIT: $limit" }
    }

    companion object {
        const val MAX_LIMIT = 50
    }
}
