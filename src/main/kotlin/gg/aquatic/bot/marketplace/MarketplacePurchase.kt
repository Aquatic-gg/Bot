package gg.aquatic.bot.marketplace

import gg.aquatic.bot.punishment.PaymentRef
import java.time.Instant

/**
 * A purchase as a marketplace reports it. [payment] is both the key under which one purchase links to one license and the
 * reference a refund blacklists: BuiltByBit `<resource_id>-<buyer_id>`, SpigotMC the PayPal transaction id. [buyerRef] is
 * the marketplace's id of the buyer, never a name or an e-mail address. [expiresAt] is null for a permanent license.
 */
data class MarketplacePurchase(
    val payment: PaymentRef,
    val buyerRef: String,
    val productId: Long,
    val expiresAt: Instant?,
    val state: PurchaseState,
)
