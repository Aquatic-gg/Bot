package gg.aquatic.bot.reviews

import java.time.Instant

/** A stored staff-entered review. [text] is null only for a deleted one. */
data class Review(
    val id: Long,
    val rating: Int?,
    val text: String?,
    val author: String?,
    val reviewedAt: Instant?,
    val sortAt: Instant,
    val state: ReviewState,
    val moderation: ModerationMark?,
    val firstSeenAt: Instant,
)
