package gg.aquatic.bot.reviews

import java.time.Instant

/** One review of a complete marketplace answer, already cleaned; it holds no buyer id. */
data class ReviewRecord(
    val reviewRef: String,
    val rating: Int,
    val text: String,
    val reviewedAt: Instant,
    val verifiedBuyer: Boolean,
    val sourceUrl: String?,
)
