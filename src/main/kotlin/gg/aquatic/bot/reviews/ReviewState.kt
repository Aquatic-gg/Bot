package gg.aquatic.bot.reviews

/** The moderation state of a review; the name is what reviews.state stores. */
enum class ReviewState {
    VISIBLE,

    /** Staff took it down; it can be restored. */
    HIDDEN,

    /** Terminal: the content is gone and the row stays so no poll or upload brings the review back. */
    DELETED,
}
