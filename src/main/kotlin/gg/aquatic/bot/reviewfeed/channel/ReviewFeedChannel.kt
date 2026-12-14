package gg.aquatic.bot.reviewfeed.channel

import gg.aquatic.bot.reviewfeed.ReviewFeedCard

/** Where review messages are posted. Every call may fail with an exception, which the caller counts as a failed write. */
interface ReviewFeedChannel {
    val channelId: Long

    /** What stops the channel from working now (not connected, channel unseen, missing permission); empty when it is usable. */
    suspend fun problems(): List<String>

    /** The bot's own messages among the channel's newest [max], newest first; so fewer than [max] when others wrote there too. */
    suspend fun recent(max: Int): List<FeedMessage>

    suspend fun send(card: ReviewFeedCard): Long

    suspend fun edit(messageId: Long, card: ReviewFeedCard): FeedEdit

    /** Deletes the message; false when it was already gone (staff took it down), which is not an error. */
    suspend fun delete(messageId: Long): Boolean
}
