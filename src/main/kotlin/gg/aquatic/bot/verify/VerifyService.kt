package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitOAuthClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitProvider
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.voxel.VoxelListing
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.verify.review.Proof
import gg.aquatic.bot.verify.review.ProofCheck
import gg.aquatic.bot.verify.review.ReviewService
import gg.aquatic.bot.verify.review.SubmitResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What `/verify` does for a member: a purchase claim goes to the marketplace's provider and every active purchase it proves
 * is linked; the manual route stores a proof for staff. Both answer with the text the member sees. The provider is asked
 * outside any transaction, one lookup per member at a time, within [lookupBudget]. The flow knows no marketplace by name:
 * what a provider asks for and proves comes from [MarketplaceProviders].
 */
class VerifyService(
    private val providers: MarketplaceProviders,
    private val listingRefs: suspend (Marketplace) -> List<ListingRef>,
    private val linker: PurchaseLinker?,
    private val limiter: AttemptLimiter,
    private val flags: ClaimFlags,
    private val holderOf: suspend (PaymentRef) -> Long?,
    private val reviews: ReviewService,
    private val products: suspend () -> List<Product>,
    private val audited: AuditedTransactions,
    private val clock: Clock,
    private val operations: MemberOperations,
    private val lookupBudget: Duration = LOOKUP_BUDGET,
) {
    private val logger = LoggerFactory.getLogger(VerifyService::class.java)
    private val lockoutAudit = AuditBurstLimit(clock, LOCKOUTS_PER_MINUTE, "verification lockouts", logger)

    /** Looks [claim] up at [marketplace] for [userId] and links what it proves. */
    suspend fun claim(userId: Long, marketplace: Marketplace, claim: PurchaseClaim): String {
        val operation = operations.enter(userId) ?: return VerifyText.TABLE_FULL
        return operation.use {
            val provider = providers[marketplace] ?: return VerifyText.NOT_AVAILABLE
            verify(userId, marketplace) { provider.lookup(claim, it) }.message
        }
    }

    private val voxelStarts = AttemptLimiter(clock)

    internal suspend fun startVoxel(guild: Long, user: Long, listing: ListingRef): Pair<String, String>? {
        val provider = providers[Marketplace.POLYMART] as? VoxelProvider ?: return null
        if (limiter.lockedOut(user) != null || voxelStarts.admit(user) != Admission.Admitted) return null
        try {
            val nonce = operations.voxel.issue(guild, user, clock.instant(), listing) ?: return null
            val url = provider.authorize(nonce) ?: return null
            return nonce to url
        } finally {
            voxelStarts.release(user)
        }
    }

    internal suspend fun finishVoxel(guild: Long, user: Long, nonce: String, code: String): String {
        val provider = providers[Marketplace.POLYMART] as? VoxelProvider ?: return VerifyText.NOT_AVAILABLE
        val selected = operations.voxel.consume(nonce, guild, user, clock.instant()) ?: return VerifyText.VOXEL_RETRY
        if (VoxelListing.active(products()).none { it.ref == selected }) return VerifyText.VOXEL_PRODUCT
        return verify(user, Marketplace.POLYMART) { listings ->
            provider.verified(nonce, code, listings.filter { it == selected })
        }.message
    }

    internal suspend fun connect(
        userId: Long,
        identify: suspend () -> ProviderResult<BuiltByBitOAuthClient.Identity>,
    ): ConnectionResult {
        val market = Marketplace.BUILTBYBIT
        val provider = providers[market] as? BuiltByBitProvider ?: return ConnectionResult.FAILED
        val result = verify(userId, market) { listings ->
            when (val identity = identify()) {
                is ProviderResult.Ok -> provider.authenticated(identity.value, listings)
                is ProviderResult.Failed -> identity
                is ProviderResult.RateLimited -> identity
                ProviderResult.InvalidClaim -> ProviderResult.InvalidClaim
            }
        }
        return result.status
    }

    private class Verification(val message: String, val status: ConnectionResult = ConnectionResult.FAILED)

    private suspend fun verify(
        userId: Long,
        marketplace: Marketplace,
        lookup: suspend (List<ListingRef>) -> ProviderResult<List<MarketplacePurchase>>,
    ): Verification {
        val linker = linker ?: return Verification(VerifyText.NOT_AVAILABLE)
        when (val admission = limiter.admit(userId)) {
            Admission.Admitted -> Unit
            is Admission.LockedOut -> return Verification(VerifyText.lockedOut(admission.wait))
            is Admission.Cooling -> return Verification(VerifyText.cooling(admission.wait))
            Admission.Busy -> return Verification(VerifyText.BUSY)
            Admission.Full -> return Verification(VerifyText.TABLE_FULL)
        }
        try {
            val listings = listingRefs(marketplace)
            val result = withTimeoutOrNull(lookupBudget) { lookup(listings) }
            return when (result) {
                null -> {
                    logger.warn("The {} lookup took longer than {}", marketplace, lookupBudget)
                    Verification(VerifyText.PROVIDER_DOWN)
                }
                ProviderResult.InvalidClaim -> Verification(failed(userId, marketplace, VerifyText.NO_MATCH))
                is ProviderResult.RateLimited -> Verification(VerifyText.PROVIDER_DOWN)
                is ProviderResult.Failed -> {
                    logger.warn("The {} lookup failed: {}", marketplace, result.reason)
                    Verification(VerifyText.PROVIDER_DOWN)
                }
                is ProviderResult.Ok -> link(userId, marketplace, linker, result.value)
            }
        } finally {
            limiter.release(userId)
        }
    }

    private suspend fun link(
        userId: Long,
        marketplace: Marketplace,
        linker: PurchaseLinker,
        purchases: List<MarketplacePurchase>,
    ): Verification {
        val outcomes = purchases.map { purchase ->
            linker.link(userId, purchase) { subject -> flagConflict(purchase, userId, subject) }
        }
        val now = clock.instant()
        val licenses = outcomes.mapNotNull { result ->
            when (result) {
                is LinkResult.Linked -> result.license
                is LinkResult.AlreadyLinked -> result.license
                else -> null
            }?.takeIf { it.grants(now) }
        }
        if (licenses.isNotEmpty()) {
            val owned = licenses.map { it.productId }.toSet()
            val names = products().filter { it.id in owned }.map { it.name }
            val fresh = outcomes.any { it is LinkResult.Linked && it.license.grants(now) }
            return Verification(if (fresh) VerifyText.linked(names) else VerifyText.ALREADY_LINKED, ConnectionResult.VERIFIED)
        }
        if (LinkResult.ListingChanged in outcomes) return Verification(VerifyText.VOXEL_PRODUCT)
        if (LinkResult.ManuallyClaimed in outcomes) return Verification(VerifyText.ALREADY_LINKED)
        val (text, status) = when {
            LinkResult.AlreadyClaimed in outcomes -> VerifyText.CLAIMED to ConnectionResult.FAILED
            outcomes.any { it is LinkResult.Blacklisted } -> VerifyText.BLACKLISTED to ConnectionResult.FAILED
            else -> VerifyText.NO_MATCH to ConnectionResult.NO_LICENSE
        }
        return Verification(failed(userId, marketplace, text), status)
    }

    /** Best effort: a failing holder lookup must not turn the purchases linked in the same claim into a failure. */
    private suspend fun flagConflict(purchase: MarketplacePurchase, userId: Long, subject: Long) {
        try {
            holderOf(purchase.payment)?.let { flags.conflict(purchase.payment, userId, it, purchase.productId, subject) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("The claim conflict of {} could not be flagged", purchase.payment.marketplace, e)
        }
    }

    /** Stores a proof for staff to review. [name], [contentType], [size] and [url] describe the attachment as Discord reports it; the file is never fetched. */
    suspend fun manual(
        userId: Long,
        marketplace: Marketplace,
        slug: String,
        name: String?,
        contentType: String?,
        size: Long,
        url: String?,
        buyerRaw: String?,
        noteRaw: String?,
    ): String {
        limiter.lockedOut(userId)?.let { return VerifyText.lockedOut(it) }
        val proof = ProofCheck.check(name, contentType, size, url) ?: return VerifyText.INVALID_PROOF
        val operation = operations.enter(userId) ?: return VerifyText.TABLE_FULL
        return operation.use { submitProof(userId, marketplace, slug, proof, buyerRaw, noteRaw) }
    }

    private suspend fun submitProof(
        userId: Long,
        marketplace: Marketplace,
        slug: String,
        proof: Proof,
        buyerRaw: String?,
        noteRaw: String?,
    ): String {
        val product = products().firstOrNull { it.slug == slug && it.status == ProductStatus.ACTIVE } ?: return VerifyText.UNKNOWN_PRODUCT
        val payment = paymentOf(marketplace, product.id, buyerRaw)
        if (payment is ManualPayment.Invalid) return VerifyText.INVALID_PAYMENT
        if (payment is ManualPayment.Unsupported) return VerifyText.NO_BUYER_ID
        return when (reviews.submit(userId, marketplace, product.id, (payment as? ManualPayment.Named)?.payment, noteRaw, proof)) {
            is SubmitResult.Submitted -> VerifyText.submitted()
            SubmitResult.UnknownProduct -> VerifyText.UNKNOWN_PRODUCT
            SubmitResult.Blacklisted -> failed(userId, marketplace, VerifyText.BLACKLISTED)
            SubmitResult.ClaimedByOther -> failed(userId, marketplace, VerifyText.CLAIMED)
            SubmitResult.AlreadyYours -> VerifyText.ALREADY_LINKED
            SubmitResult.TooManyPending -> VerifyText.TOO_MANY_PENDING
            SubmitResult.AlreadyPending -> VerifyText.ALREADY_PENDING
            SubmitResult.StaffUnreachable -> VerifyText.STAFF_UNREACHABLE
            SubmitResult.ErasureInProgress -> VerifyText.TABLE_FULL
        }
    }

    // A typed buyer id is never dropped: without a provider and a listing of the product to build the payment from it is refused.
    private suspend fun paymentOf(marketplace: Marketplace, productId: Long, buyerRaw: String?): ManualPayment {
        val buyer = buyerRaw?.trim()?.takeIf { it.isNotEmpty() } ?: return ManualPayment.None
        val provider = providers[marketplace] ?: return ManualPayment.Unsupported
        val listing = listingRefs(marketplace).firstOrNull { it.productId == productId } ?: return ManualPayment.Unsupported
        return provider.manualPayment(buyer, listing)?.let(ManualPayment::Named) ?: ManualPayment.Invalid
    }

    private sealed interface ManualPayment {
        data object None : ManualPayment

        data object Invalid : ManualPayment

        data object Unsupported : ManualPayment

        data class Named(val payment: PaymentRef) : ManualPayment
    }

    private suspend fun failed(userId: Long, marketplace: Marketplace, text: String): String {
        if (limiter.fail(userId) && lockoutAudit.admit()) recordLockout(userId, marketplace)
        return text
    }

    private suspend fun recordLockout(userId: Long, marketplace: Marketplace) {
        try {
            audited.write(ACTOR, REASON) { scope ->
                scope.record(
                    ACTION,
                    AuditTarget(AuditTargetKind.USER, scope.subject(userId)),
                    after = Snapshot(mapOf("marketplace" to marketplace.name)),
                    affected = userId,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not audit the verification lockout of a member", failure)
        }
    }

    private companion object {
        const val LOCKOUTS_PER_MINUTE = 20
        val LOOKUP_BUDGET = 20.seconds
        val ACTOR = Actor.System("verify")
        val ACTION = AuditAction("verify.rate_limited")
        val REASON = checkNotNull(Reason.parse("too many failed verification attempts"))
    }
}
