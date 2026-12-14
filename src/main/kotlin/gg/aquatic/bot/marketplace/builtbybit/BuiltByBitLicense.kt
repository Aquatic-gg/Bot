package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef

/**
 * One license of a BuiltByBit resource as the licenses endpoint lists it. BuiltByBit licenses carry no purchase id, so a
 * purchase is named `<resource_id>-<buyer_id>`: the pair the marketplace allows once.
 */
data class BuiltByBitLicense(val contentId: Long, val buyerId: Long, val state: PurchaseState) {
    val payment = paymentOf(contentId, buyerId)

    /** The purchase of our product [productId], which lists this resource. */
    fun toPurchase(productId: Long) = MarketplacePurchase(
        payment = payment,
        buyerRef = buyerId.toString(),
        productId = productId,
        expiresAt = (state as? PurchaseState.Active)?.expiresAt,
        state = state,
    )

    companion object {
        /** The one place that spells a BuiltByBit payment, so a license and a manual review of the same buyer name the same one. */
        fun paymentOf(contentId: Long, buyerId: Long) = PaymentRef(Marketplace.BUILTBYBIT, "$contentId-$buyerId")
    }
}
