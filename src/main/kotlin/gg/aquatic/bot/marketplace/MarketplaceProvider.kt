package gg.aquatic.bot.marketplace

import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef

/**
 * One marketplace's side of verification. The interface names no poll window, cursor or webhook, so a marketplace that
 * reports a purchase hours late (SpigotMC through PayPal) fits it as well as one that answers at once.
 */
interface MarketplaceProvider {
    val marketplace: Marketplace

    /** The most purchases [refresh] takes in one call. */
    val maxBatch: Int

    /** The fields `/verify` shows for this marketplace; one proof field unless the provider needs a second factor. */
    val prompt: ClaimPrompt get() = ClaimPrompt("Proof", ClaimPrompt.MAX_FIELD)

    /**
     * The payment a member's own id [input] names for the product listed as [listing], so a manual review and a purchase of
     * the same payment share one reference. Null when [input] is not a valid id here or this marketplace cannot derive a
     * payment from one: a wrong reference is never made up.
     */
    fun manualPayment(input: String, listing: ListingRef): PaymentRef? = null

    /** The purchases [claim] proves among the [listings] of this marketplace. */
    suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>>

    /**
     * The current state of every purchase in [tracked]; a purchase the answer does not list is [PurchaseState.Absent], and one
     * the provider cannot judge (it could not prove it sees the listing) is [PurchaseState.Unknown] and counts no miss.
     */
    suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>>
}
