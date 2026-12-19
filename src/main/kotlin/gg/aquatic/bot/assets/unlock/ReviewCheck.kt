package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.product.Marketplace
import java.time.Instant

/** The last check of a member for a product on a marketplace: when it ran and what it said, nothing the marketplace returned. */
data class ReviewCheck(
    val memberDiscordId: Long,
    val productId: Long,
    val marketplace: Marketplace,
    val outcome: ReviewCheckOutcome,
    val checkedAt: Instant,
)
