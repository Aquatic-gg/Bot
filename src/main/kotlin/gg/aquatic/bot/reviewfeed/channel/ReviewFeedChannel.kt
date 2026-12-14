package gg.aquatic.bot.reviewfeed.channel

import gg.aquatic.bot.reviewfeed.ReviewFeedCard

/** Where review messages are posted. Every call may fail with an exception, which the caller counts as a failed write. */
interface ReviewFeedChannel {
    val channelId: Long

    /** What stops the channel from working now (not connected, channel unseen, missing permission); empty when it is usable. */
    suspend fun problems(): List<String>

    /** The bot's own newest messages, newest first, at most [max]. */
    suspend fun recent(max: Int): List<FeedMessage>

    suspend fun send(card: ReviewFeedCard): Long

    suspend fun edit(messageId: Long, card: ReviewFeedCard): FeedEdit

    /** Deletes the message; one that is already gone is not an error. */
    suspend fun delete(messageId: Long)
}
