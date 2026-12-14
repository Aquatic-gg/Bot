package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.reviewfeed.channel.FeedEdit
import gg.aquatic.bot.reviewfeed.channel.FeedMessage
import gg.aquatic.bot.reviewfeed.channel.ReviewFeedChannel

class FakeReviewFeedChannel : ReviewFeedChannel {
    override val channelId = 900L
    var problems: List<String> = emptyList()
    var failSends = 0
    var failReads = false
    val messages = linkedMapOf<Long, ReviewFeedCard>()
    var sends = 0
    var edits = 0
    var deletes = 0
    private var nextId = 1L

    /** A message that exists in the channel although no row knows it, as after a crash between post and store. */
    fun plant(card: ReviewFeedCard): Long = nextId++.also { messages[it] = card }

    override suspend fun problems() = problems

    override suspend fun recent(max: Int): List<FeedMessage> {
        check(!failReads) { "history unreadable" }
        return messages.entries.reversed().take(max).map { FeedMessage(it.key, it.value.footer) }
    }

    override suspend fun send(card: ReviewFeedCard): Long {
        sends++
        check(failSends-- <= 0) { "send failed" }
        return plant(card)
    }

    override suspend fun edit(messageId: Long, card: ReviewFeedCard): FeedEdit {
        edits++
        if (messageId !in messages) return FeedEdit.Missing
        messages[messageId] = card
        return FeedEdit.Edited
    }

    override suspend fun delete(messageId: Long): Boolean {
        deletes++
        return messages.remove(messageId) != null
    }
}
