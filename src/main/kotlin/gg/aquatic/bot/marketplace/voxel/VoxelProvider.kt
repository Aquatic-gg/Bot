package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef

internal class VoxelProvider(private val client: VoxelClient) : MarketplaceProvider {
    override val marketplace = Marketplace.POLYMART
    override val maxBatch = 1

    suspend fun authorize(nonce: String) = client.authorize(nonce)

    override fun manualPayment(input: String, listing: ListingRef): PaymentRef? {
        if (!VoxelClient.ID.matches(input) || !VoxelClient.ID.matches(listing.externalId)) return null
        return PaymentRef(marketplace, "${listing.externalId}-$input")
    }

    override suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>) = ProviderResult.InvalidClaim

    suspend fun verified(nonce: String, code: String, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>> {
        if (listings.distinctBy { it.externalId }.size != listings.size) return incomplete()
        if (!code.matches(Regex("[!-~]{1,512}"))) return ProviderResult.InvalidClaim
        val buyer = client.identify(nonce, code) ?: return incomplete()
        val purchases = mutableListOf<MarketplacePurchase>()
        for (listing in listings) {
            val payment = manualPayment(buyer, listing) ?: return incomplete()
            when (client.purchased(buyer, listing.externalId)) {
                true -> purchases += MarketplacePurchase(payment, buyer, listing.productId, null, PurchaseState.Active(null))
                false -> continue
                null -> return incomplete()
            }
        }
        return ProviderResult.Ok(purchases)
    }

    override suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>> {
        val item = tracked.singleOrNull() ?: return incomplete()
        val resource = item.payment.reference.substringBefore('-')
        if (manualPayment(item.buyerRef, ListingRef(item.productId, resource)) != item.payment) return incomplete()
        // Voxel supplies no reliable reason for a missing confirmation. Never infer a refund or extend a timed license.
        if (client.purchased(item.buyerRef, resource) != true) return incomplete()
        return ProviderResult.Ok(mapOf(item.payment to PurchaseState.Active(item.lastExpiresAt)))
    }

    private fun incomplete() = ProviderResult.Failed("Incomplete Voxel.shop purchase data", unreadable = true)
}
