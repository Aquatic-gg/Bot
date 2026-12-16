package gg.aquatic.bot.verify.review

/** The staff-only place where reviews and claim conflicts are posted. An implementation throws [ReviewChannelUnavailable] when it cannot post. */
interface ReviewChannel {
    /** What keeps the channel from being used: missing, missing permissions, or visible to everyone. Empty when it is fit. */
    suspend fun problems(): List<String>

    /** Posts the review with Approve and Deny buttons and returns the id of the message. */
    suspend fun postReview(card: ReviewCard): Long

    suspend fun postFlag(flag: ClaimFlag)

    suspend fun postReminder(reviewId: Long)

    /** Replaces the text of the review message [messageId] with [text] and removes its buttons. */
    suspend fun markDecided(messageId: Long, text: String)
}
