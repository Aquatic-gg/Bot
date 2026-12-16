package gg.aquatic.bot.marketplace.store

import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.punishment.PaymentRef
import java.time.Instant

/** A stored purchase with the bookkeeping the poller keeps. [misses] counts complete answers that did not list it, the first at [firstMissedAt]. */
data class PurchaseRecord(
    val id: Long,
    val payment: PaymentRef,
    val buyerRef: String,
    val productId: Long,
    val licenseId: Long,
    val status: PurchaseLinkStatus,
    val lastExpiresAt: Instant?,
    val misses: Int,
    val firstMissedAt: Instant?,
    val lastSeenAt: Instant?,
    val blacklistedAt: Instant?,
) {
    fun tracked() = TrackedPurchase(id, payment, buyerRef, productId, licenseId, lastExpiresAt)
}
