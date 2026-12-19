package gg.aquatic.bot.assets.unlock

/** [before] is the id of the last check of the previous page; checks are listed newest first. */
data class ReviewCheckFilter(
    val memberDiscordId: Long? = null,
    val productId: Long? = null,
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
