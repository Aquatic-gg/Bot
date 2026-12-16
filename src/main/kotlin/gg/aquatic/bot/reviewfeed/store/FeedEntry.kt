package gg.aquatic.bot.reviewfeed.store

import gg.aquatic.bot.product.Marketplace
import java.time.OffsetDateTime

/** The feed's record of one review: ids, the message it became and the hash of its card, never the review's text or author. */
data class FeedEntry(
    val marketplace: Marketplace,
    val reviewRef: String,
    val listingRef: String,
    val productId: Long,
    val state: FeedState,
    val channelId: Long?,
    val messageId: Long?,
    val contentHash: String?,
    val misses: Int,
    val attempts: Int,
    val updatedAt: OffsetDateTime,
)
