package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * BuiltByBit's side of verification. The buyer id is public on BuiltByBit, so a claim needs a second factor: the id of a
 * transaction of that buyer, which [lookup] checks against the purchases endpoint before it reads any license. A claim
 * that fails either factor is [ProviderResult.InvalidClaim] without saying which.
 *
 * [refresh] reports a purchase as [PurchaseState.Absent] only when this pass proved the token sees its resource: the answer
 * lists a license of it, or [BuiltByBitClient.probe] (one license of the resource, no buyer filter) returns one, remembered
 * for [PROOF_TTL], and the buyer of that license (the canary) is then asked together with the batch in a second query, which
 * must list a license of the resource. An empty list is what BuiltByBit answers for a resource the token cannot see, for one
 * nobody bought (live, 2026-12-17) and for a query whose filter it misread, so such a purchase is [PurchaseState.Unknown] and
 * never counts a miss. A resource whose license list is empty (no sale, or every license deleted) therefore cannot be proven.
 *
 * NOT_VERIFIED: the unit of `end_date` and of `retry-after`, whether
 * the buyer can see the `external_tid` of their own purchase, which is the transaction id the member is asked for, and
 * whether a refunded license stays listed with `active=false` or is deleted (a resource whose only license was refunded
 * then proves nothing and its purchase stays Unknown).
 */
class BuiltByBitProvider(
    private val client: BuiltByBitClient,
    private val clock: Clock = Clock.systemUTC(),
) : MarketplaceProvider {
    // Bounded by the resources of the listings; read and written only by the poll job.
    private val proofs = ConcurrentHashMap<Long, Proof>()

    override val marketplace = Marketplace.BUILTBYBIT
    override val maxBatch = MAX_BATCH
    override val prompt = ClaimPrompt("BuiltByBit buyer id", BUYER_MAX, "Transaction id", TRANSACTION_MAX)

    override fun manualPayment(input: String, listing: ListingRef): PaymentRef? {
        val buyer = input.trim().takeIf { BUYER.matches(it) }?.toLongOrNull() ?: return null
        val resource = resourceOf(listing) ?: return null
        return BuiltByBitLicense.paymentOf(resource, buyer)
    }

    override suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>> {
        val buyer = claim.proof.takeIf { BUYER.matches(it) }?.toLongOrNull() ?: return ProviderResult.InvalidClaim
        val transaction = claim.account?.takeIf { TRANSACTION.matches(it) } ?: return ProviderResult.InvalidClaim
        val products = listings.mapNotNull { listing -> resourceOf(listing)?.let { it to listing.productId } }.toMap()
        if (products.isEmpty()) return ProviderResult.Failed("no listing to verify against")
        val bought = when (val answer = client.purchases(products.keys, listOf(buyer), listOf(transaction))) {
            is ProviderResult.Ok -> answer.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(answer.wait)
            is ProviderResult.Failed -> return ProviderResult.Failed(answer.reason)
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        if (bought.none { it.buyerId == buyer && it.externalTid == transaction && it.contentId in products }) return ProviderResult.InvalidClaim
        return licenses(buyer, products)
    }

    internal suspend fun authenticated(
        identity: BuiltByBitOAuthClient.Identity,
        listings: List<ListingRef>,
    ): ProviderResult<List<MarketplacePurchase>> {
        val products = listings.mapNotNull { listing -> resourceOf(listing)?.let { it to listing.productId } }.toMap()
        if (products.isEmpty()) return ProviderResult.Failed("no listing to verify against")
        return licenses(identity.buyer, products)
    }

    private suspend fun licenses(buyer: Long, products: Map<Long, Long>): ProviderResult<List<MarketplacePurchase>> {
        return when (val answer = client.licenses(products.keys, listOf(buyer))) {
            is ProviderResult.Ok -> ProviderResult.Ok(
                answer.value.filter { it.buyerId == buyer }.groupBy { it.payment }.values.mapNotNull { licenses ->
                    val license = licenses.first()
                    val product = products[license.contentId] ?: return@mapNotNull null
                    license.copy(state = stateOf(licenses)).toPurchase(product)
                },
            )
            is ProviderResult.RateLimited -> ProviderResult.RateLimited(answer.wait)
            is ProviderResult.Failed -> ProviderResult.Failed(answer.reason)
            ProviderResult.InvalidClaim -> ProviderResult.InvalidClaim
        }
    }

    override suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>> {
        if (tracked.isEmpty()) return ProviderResult.Ok(emptyMap())
        val keys = tracked.map { purchase -> keyOf(purchase.payment) ?: return ProviderResult.Failed("unreadable payment reference") }
        val answer = when (val result = client.licenses(keys.map { it.first }, keys.map { it.second })) {
            is ProviderResult.Ok -> result.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> return result
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        val byPayment = answer.groupBy { it.payment }
        val listed = answer.mapTo(HashSet()) { it.contentId }
        val now = clock.instant()
        proofs.values.removeIf { !it.at.plus(PROOF_TTL).isAfter(now) }
        val states = HashMap<PaymentRef, PurchaseState>()
        val canaries = HashMap<Long, Long?>()
        val unproven = ArrayList<Pair<TrackedPurchase, Pair<Long, Long>>>()
        for ((purchase, key) in tracked.zip(keys)) {
            val state = stateOf(byPayment[purchase.payment].orEmpty())
            if (state != PurchaseState.Absent || key.first in listed) {
                states[purchase.payment] = state
                continue
            }
            if (!canaries.containsKey(key.first)) {
                canaries[key.first] = when (val proof = canaryOf(key.first, now)) {
                    is ProviderResult.Ok -> proof.value
                    is ProviderResult.RateLimited -> return ProviderResult.RateLimited(proof.wait)
                    // A probe that cannot be read proves nothing; it delays a refund and never wedges the batch.
                    is ProviderResult.Failed -> null
                    ProviderResult.InvalidClaim -> null
                }
            }
            if (canaries[key.first] == null) states[purchase.payment] = PurchaseState.Unknown else unproven += purchase to key
        }
        if (unproven.isNotEmpty()) {
            // The empty answer is trusted only when a second, differently shaped one lists a license of the resource: the
            // canary buyer is known to hold one, so an answer that still lists none of it is the wrong one, not a refund.
            val asked = keys.map { it.second } + unproven.mapNotNull { canaries[it.second.first] }
            val again = when (val result = client.licenses(keys.map { it.first }, asked)) {
                is ProviderResult.Ok -> result.value
                is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
                is ProviderResult.Failed -> emptyList()
                ProviderResult.InvalidClaim -> emptyList()
            }
            val againBy = again.groupBy { it.payment }
            val againListed = again.mapTo(HashSet()) { it.contentId }
            for ((purchase, key) in unproven) {
                val state = stateOf(againBy[purchase.payment].orEmpty())
                states[purchase.payment] = when {
                    state != PurchaseState.Absent -> state
                    key.first in againListed -> PurchaseState.Absent
                    else -> PurchaseState.Unknown
                }
            }
        }
        return ProviderResult.Ok(states)
    }

    private suspend fun canaryOf(resource: Long, now: Instant): ProviderResult<Long?> {
        proofs[resource]?.let { if (it.at.plus(PROOF_TTL).isAfter(now)) return ProviderResult.Ok(it.canary) }
        val result = client.probe(resource)
        if (result is ProviderResult.Ok) proofs[resource] = Proof(result.value, now)
        return result
    }

    private class Proof(val canary: Long?, val at: Instant)

    // A buyer holding several records of one resource counts as active while any of them is; the longest one wins.
    private fun stateOf(licenses: List<BuiltByBitLicense>): PurchaseState {
        val active = licenses.map { it.state }.filterIsInstance<PurchaseState.Active>()
        if (active.isEmpty()) return PurchaseState.Absent
        if (active.any { it.expiresAt == null }) return PurchaseState.Active(null)
        return active.maxBy { checkNotNull(it.expiresAt) }
    }

    private fun resourceOf(listing: ListingRef): Long? = listing.externalId.toLongOrNull()?.takeIf { it >= 1 }

    private fun keyOf(payment: PaymentRef): Pair<Long, Long>? {
        val match = REFERENCE.matchEntire(payment.reference) ?: return null
        val resource = match.groupValues[1].toLongOrNull() ?: return null
        val buyer = match.groupValues[2].toLongOrNull() ?: return null
        return resource to buyer
    }

    private companion object {
        /** Below the shortest poll interval (5 minutes), so a proof is reused within one run only, and far below the 30 minutes between two misses. */
        private val PROOF_TTL: Duration = Duration.ofMinutes(4)

        private const val MAX_BATCH = 50
        private const val BUYER_MAX = 10
        private const val TRANSACTION_MAX = 64
        private val BUYER = Regex("^[1-9][0-9]{0,9}$")
        private val TRANSACTION = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val REFERENCE = Regex("^([1-9][0-9]{0,9})-([1-9][0-9]{0,9})$")
    }
}
