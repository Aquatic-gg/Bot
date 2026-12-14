package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.product.Marketplace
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

    data class Delete(
        override val marketplace: Marketplace,
        override val reviewRef: String,
        val messageId: Long,
    ) : FeedWrite
}
