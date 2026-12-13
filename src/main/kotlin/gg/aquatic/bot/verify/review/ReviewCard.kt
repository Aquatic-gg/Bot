package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace

/** What staff see of a pending review: every text but the ids is member input and is shown as plain text. */
data class ReviewCard(
    val reviewId: Long,
    val userId: Long,
    val marketplace: Marketplace,
    val productName: String,
    val paymentRef: String?,
    val note: String?,
    val proof: Proof,
)
