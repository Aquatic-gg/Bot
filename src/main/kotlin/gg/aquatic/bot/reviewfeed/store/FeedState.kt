package gg.aquatic.bot.reviewfeed.store

/** Where a review stands in the feed; the name is what review_feed_entries.state stores. */
enum class FeedState {
    /** Existed when the feed first looked at its listing; never posted. */
    SEEDED,

    /** Claimed for a post that may or may not have been sent. */
    PENDING,
    POSTED,

    /**
     * Staff deleted the message in Discord, or (migration V30) had hidden or deleted the review on the website; moderation
     * wins, so it is never claimed, posted, edited or deleted again.
     */
    HIDDEN,

    /**
     * The marketplace no longer lists the review: its message was deleted, was not found for a claim whose post may never have
     * gone out, or is left in a channel the feed no longer uses. A review that is listed again is posted again.
     */
    REMOVED,

    /** The post failed too often to try again. */
    FAILED,
}
