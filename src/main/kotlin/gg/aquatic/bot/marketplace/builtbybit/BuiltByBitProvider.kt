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
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * BuiltByBit's side of verification. The buyer id is public on BuiltByBit, so a claim needs a second factor: the id of a
 * transaction of that buyer, which [lookup] checks against the purchases endpoint before it reads any license. A claim
 * that fails either factor is [ProviderResult.InvalidClaim] without saying which.
 *
 * [refresh] reports a purchase as [PurchaseState.Absent] only when this pass proved the token sees its resource: the answer
 * lists a license of it, or [BuiltByBitClient.probe] (one license of the resource, no buyer filter) returns one, remembered
 * for [PROOF_TTL] on a monotonic clock (the wall clock is not used, a step of it cannot extend a proof), and the buyer of that
 * license (the canary) is then asked together with the batch in a second query, which must list a license of the resource
 * held by the canary and every buyer the first answer listed. Live (2026-12-17) `buyer_ids=a,b,c` lists all three buyers, so
 * the comma list is honoured; the second condition guards against a filter that stops doing so. The guard has a limit: when
 * the first answer lists no row at all (a single-resource batch whose purchases are all absent, or every row absent) there
 * is no buyer to check and `answer.all {...}` is vacuously true, so a filter honouring only the canary is not caught; that
 * case rests on the live check above. An empty list is what BuiltByBit answers for a resource the token cannot see, for one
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
    private val time: TimeSource = TimeSource.Monotonic,
) : MarketplaceProvider {
    private val logger = LoggerFactory.getLogger("gg.aquatic.bot.marketplace.BuiltByBitProvider")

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
        proofs.values.removeIf { !it.fresh() }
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
                canaries[key.first] = when (val proof = canaryOf(key.first)) {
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
                is ProviderResult.Failed -> {
                    logger.warn("second query failed, {} purchases stay unknown: {}", unproven.size, result.reason)
                    emptyList()
                }
                ProviderResult.InvalidClaim -> {
                    logger.warn("second query was refused as an invalid claim, {} purchases stay unknown", unproven.size)
                    emptyList()
                }
            }
            val againBy = again.groupBy { it.payment }
            val againHeld = again.mapTo(HashSet()) { it.contentId to it.buyerId }
            // Buyers the first answer proved present must reappear, or the filter dropped part of the asked list. With no
            // row in the first answer there is nothing to check and this holds vacuously.
            val witnessed = answer.all { (it.contentId to it.buyerId) in againHeld }
            val doubted = sortedSetOf<Long>()
            for ((purchase, key) in unproven) {
                val state = stateOf(againBy[purchase.payment].orEmpty())
                val canaryListed = canaries[key.first]?.let { key.first to it in againHeld } == true
                states[purchase.payment] = when {
                    state != PurchaseState.Absent -> state
                    canaryListed && witnessed -> PurchaseState.Absent
                    else -> {
                        doubted += key.first
                        PurchaseState.Unknown
                    }
                }
            }
            if (again.isNotEmpty() && doubted.isNotEmpty()) {
                logger.warn(
                    "second answer lacked the canary or a buyer of the first answer, purchases of resources {} stay unknown",
                    doubted,
                )
            }
        }
        return ProviderResult.Ok(states)
    }

    private suspend fun canaryOf(resource: Long): ProviderResult<Long?> {
        proofs[resource]?.let { if (it.fresh()) return ProviderResult.Ok(it.canary) }
        val result = client.probe(resource)
        when (result) {
            is ProviderResult.Ok -> proofs[resource] = Proof(result.value, time.markNow())
            is ProviderResult.Failed -> logger.warn("probe of resource {} failed, its purchases stay unknown: {}", resource, result.reason)
            ProviderResult.InvalidClaim -> logger.warn("probe of resource {} was refused as an invalid claim, its purchases stay unknown", resource)
            is ProviderResult.RateLimited -> Unit
        }
        return result
    }

    private class Proof(val canary: Long?, val at: TimeMark) {
        fun fresh() = at.elapsedNow() < PROOF_TTL
    }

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
        private val PROOF_TTL = 4.minutes

        private const val MAX_BATCH = 50
        private const val BUYER_MAX = 10
        private const val TRANSACTION_MAX = 64
        private val BUYER = Regex("^[1-9][0-9]{0,9}$")
        private val TRANSACTION = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val REFERENCE = Regex("^([1-9][0-9]{0,9})-([1-9][0-9]{0,9})$")
    }
}
