package gg.aquatic.bot.reviewfeed.store

/** Where a review stands in the feed; the name is what review_feed_entries.state stores. */
enum class FeedState {
    /** Existed when the feed first looked at its listing; never posted. */
    SEEDED,

    /** Claimed for a post that may or may not have been sent. */
    PENDING,
    POSTED,

    /** Staff deleted the message in Discord; moderation wins, so it is never posted again. */
    HIDDEN,

    /**
     * The message was taken down: the marketplace no longer lists the review, or staff hid or deleted it in the review
     * store. A review that is listed and visible again is posted again.
     */
    REMOVED,

    /** The post failed too often to try again. */
    FAILED,
}
