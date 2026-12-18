package gg.aquatic.bot.reviews

import java.time.Instant

/** A validated staff-uploaded review; [hash] is the content hash that makes a repeated upload a no-op. */
data class ImportedReview(
    val hash: String,
    val author: String,
    val productId: Long?,
    val rating: Int?,
    val text: String,
    val reviewedAt: Instant?,
    val sourceUrl: String?,
)
