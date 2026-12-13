package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace

/** A stored review. [paymentRef] is a validated payment reference when the member gave one. */
data class VerificationReview(
    val id: Long,
    val userId: Long,
    val marketplace: Marketplace,
    val productId: Long,
    val paymentRef: String?,
    val note: String?,
    val proof: Proof,
    val status: ReviewStatus,
    val messageId: Long?,
)
