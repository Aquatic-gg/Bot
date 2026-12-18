package gg.aquatic.bot.reviews

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/** A stored review. [text] is null while a backfilled marketplace review waits for its next complete answer, and for a deleted one. */
data class Review(
    val id: Long,
    val origin: ReviewOrigin,
    val marketplace: Marketplace?,
    val reviewRef: String?,
    val product: ReviewProduct?,
    val rating: Int?,
    val text: String?,
    val author: String?,
    val reviewedAt: Instant?,
    val sortAt: Instant,
    val sourceUrl: String?,
    val verifiedBuyer: Boolean,
    val state: ReviewState,
    val moderation: ModerationMark?,
    val delisted: Boolean,
    val firstSeenAt: Instant,
) {
    val contentPending: Boolean get() = text == null && state != ReviewState.DELETED
}
