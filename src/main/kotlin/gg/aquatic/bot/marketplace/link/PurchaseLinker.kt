package gg.aquatic.bot.marketplace.link

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.SyncResult
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.store.PurchaseInsert
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.marketplace.store.PurchaseRecord
import gg.aquatic.bot.marketplace.voxel.VoxelListing
import gg.aquatic.bot.privacy.ErasedPaymentTable
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.punishment.VerificationVerdict
import java.time.Clock
import java.time.Instant

/**
 * Gives a member the license a marketplace purchase stands for. One purchase links to one license: the license and the
 * purchase row are written together under a lock on the payment, so two members claiming it at once cannot both win.
 * A blacklisted member or payment is refused before anything is written. A staff approval in [otherClaims]
 * reserves the payment even for the same holder so a timed license cannot become permanent.
 */
class PurchaseLinker(
    private val audited: AuditedTransactions,
    private val guard: VerificationGuard,
    private val licenses: LicenseStore,
    private val sync: LicenseSync,
    private val links: PurchaseLinks,
    private val clock: Clock = Clock.systemUTC(),
    private val otherClaims: OtherClaims = OtherClaims.None,
) {
    /** [onConflict] runs after commit with the claimant's subject as it was when the conflict was detected. */
    suspend fun link(holderDiscordId: Long, purchase: MarketplacePurchase, onConflict: (suspend (Long) -> Unit)? = null): LinkResult {
        val verdict = guard.check(holderDiscordId, purchase.payment, purchase.productId)
        if (verdict != VerificationVerdict.Allowed) return LinkResult.Blacklisted(verdict)
        val state = purchase.state as? PurchaseState.Active ?: return LinkResult.NotActive
        val expiresAt = state.expiresAt
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) return LinkResult.Expired
        val source = LicenseSource.valueOf(purchase.payment.marketplace.name)
        return audited.write(ACTOR, REASON) { scope ->
            fun conflict(): LinkResult {
                if (onConflict != null) {
                    val subject = scope.subject(holderDiscordId)
                    scope.afterCommit { onConflict(subject) }
                }
                return LinkResult.AlreadyClaimed
            }
            scope.tx.exec("LOCK TABLE erased_payments IN ROW SHARE MODE")
            links.lockPayment(scope, purchase.payment)
            // The poller's commit locks the poll state, then the row, then the license; a claim of a stored purchase takes them in that order too.
            if (links.peekStatus(scope, purchase.payment) != null) links.lockPollState(scope, purchase.payment.marketplace)
            val existing = links.lockByPayment(scope, purchase.payment)
            if (purchase.payment.marketplace == Marketplace.POLYMART) {
                if ((existing != null && existing.productId != purchase.productId) || !VoxelListing.lockCurrent(scope.tx, purchase)) {
                    scope.noChange()
                    return@write LinkResult.ListingChanged
                }
            }
            if (existing != null) {
                scope.noChange()
                val license = licenses.read(scope.tx, listOf(existing.licenseId)).single()
                if (license.holderDiscordId != holderDiscordId) return@write conflict()
                if (existing.status != PurchaseLinkStatus.EXPIRED) return@write LinkResult.AlreadyLinked(license)
                return@write renewed(scope, existing, license, expiresAt)
            }
            val other = otherClaims.claimantOf(scope, purchase.payment)
            if (ErasedPaymentTable.contains(scope.tx, purchase.payment)) {
                scope.noChange()
                return@write LinkResult.AlreadyClaimed
            }
            if (other != null) {
                scope.noChange()
                return@write if (other == holderDiscordId) LinkResult.ManuallyClaimed else conflict()
            }
            val license = licenses.create(scope, purchase.productId, holderDiscordId, source, expiresAt)
            val stored = links.insert(scope, purchase.payment, purchase.buyerRef, purchase.productId, license.id, expiresAt)
            check(stored is PurchaseInsert.Inserted) { "A payment held under its own lock was claimed by another transaction" }
            LinkResult.Linked(license)
        }
    }

    // The poller never asks about an EXPIRED purchase, so the member's own claim is what carries a renewal made after it ended.
    private fun renewed(scope: AuditScope, row: PurchaseRecord, license: License, reported: Instant?): LinkResult {
        val next = links.nextExpiry(license.expiresAt, reported)
        if (sync.apply(scope, license.id, LicenseStatus.ACTIVE, next) == SyncResult.Locked) return LinkResult.AlreadyLinked(license)
        links.setStatus(scope, row.id, PurchaseLinkStatus.ACTIVE)
        links.recordSeen(scope, row.id, reported, clock.instant())
        return LinkResult.Linked(licenses.read(scope.tx, listOf(license.id)).single())
    }

    private companion object {
        val ACTOR = Actor.System("marketplace")
        val REASON = checkNotNull(Reason.parse("marketplace purchase linked"))
    }
}
