package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviewfeed.store.FeedState
import java.time.Instant

/** One change the planner wants made in the channel; the [FeedWriter] performs it and records the outcome. */
sealed interface FeedWrite {
    val marketplace: Marketplace
    val reviewRef: String

    /** [recovering] is set for a row claimed by an earlier pass, whose message may already exist. */
    data class Post(
        override val marketplace: Marketplace,
        override val reviewRef: String,
        val card: ReviewFeedCard,
        val createdAt: Instant,
        val recovering: Boolean,
    ) : FeedWrite

    data class Edit(
        override val marketplace: Marketplace,
        override val reviewRef: String,
        val messageId: Long,
        val card: ReviewFeedCard,
    ) : FeedWrite

    /** [messageId] is null for a claimed row whose post may have gone out unstored; its message is then found by [footer]. */
    data class Delete(
        override val marketplace: Marketplace,
        override val reviewRef: String,
        val messageId: Long?,
        val footer: String,
        val from: FeedState,
    ) : FeedWrite
}
