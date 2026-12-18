package gg.aquatic.bot.reviews

/** Where a review came from; the name is what reviews.origin stores. */
enum class ReviewOrigin {
    /** Learned from a marketplace's review list. */
    MARKETPLACE,

    /** Uploaded by staff. */
    IMPORTED,
}
