package gg.aquatic.bot.reviews

/** The staff list filters; a null field does not filter. */
data class ReviewFilter(
    val productId: Long? = null,
    val rating: Int? = null,
    val state: ReviewState? = null,
    val origin: ReviewOrigin? = null,
)
