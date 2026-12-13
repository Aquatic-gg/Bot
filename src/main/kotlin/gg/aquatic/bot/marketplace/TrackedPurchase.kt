package gg.aquatic.bot.marketplace

import gg.aquatic.bot.punishment.PaymentRef
import java.time.Instant

/** A linked purchase the poller asks its provider about. [lastExpiresAt] is the expiry last seen, null for a permanent license. */
data class TrackedPurchase(
    val id: Long,
    val payment: PaymentRef,
    val buyerRef: String,
    val productId: Long,
    val licenseId: Long,
    val lastExpiresAt: Instant?,
)
