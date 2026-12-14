package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace

/** A member named a payment another member already holds. Only staff see it: it names both members. */
data class ClaimFlag(
    val marketplace: Marketplace,
    val paymentRef: String,
    val claimantId: Long,
    val holderId: Long,
)
