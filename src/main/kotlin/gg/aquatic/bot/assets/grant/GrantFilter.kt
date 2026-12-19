package gg.aquatic.bot.assets.grant

/** [before] is the id of the last grant of the previous page; grants are listed newest first. */
data class GrantFilter(
    val memberDiscordId: Long? = null,
    val productId: Long? = null,
    val assetId: Long? = null,
    val includeRevoked: Boolean = false,
    val before: Long? = null,
    val limit: Int = MAX_LIMIT,
) {
    init {
        require(limit in 1..MAX_LIMIT) { "limit must be 1..$MAX_LIMIT: $limit" }
    }

    companion object {
        const val MAX_LIMIT = 50
    }
}
