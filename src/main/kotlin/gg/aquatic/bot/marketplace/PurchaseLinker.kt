package gg.aquatic.bot.marketplace

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.punishment.VerificationVerdict
import org.jetbrains.exposed.v1.core.VarCharColumnType
import java.time.Clock

/**
 * Gives a member the license a marketplace purchase stands for. One purchase links to one license: the license and the
 * purchase row are written together under a lock on the payment, so two members claiming it at once cannot both win.
 * A blacklisted member or payment is refused before anything is written.
 */
class PurchaseLinker(
    private val audited: AuditedTransactions,
    private val guard: VerificationGuard,
    private val licenses: LicenseStore,
    private val links: PurchaseLinks,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun link(holderDiscordId: Long, purchase: MarketplacePurchase): LinkResult {
        val verdict = guard.check(holderDiscordId, purchase.payment, purchase.productId)
        if (verdict != VerificationVerdict.Allowed) return LinkResult.Blacklisted(verdict)
        val state = purchase.state as? PurchaseState.Active ?: return LinkResult.NotActive
        val expiresAt = state.expiresAt
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) return LinkResult.Expired
        val source = LicenseSource.valueOf(purchase.payment.marketplace.name)
        return audited.write(ACTOR, REASON) { scope ->
            serialise(scope, "marketplace_purchase:${purchase.payment.marketplace.name}:${purchase.payment.reference}")
            val existing = links.lockByPayment(scope, purchase.payment)
            if (existing != null) {
                scope.noChange()
                val license = licenses.read(scope.tx, listOf(existing.licenseId)).single()
                return@write if (license.holderDiscordId == holderDiscordId) LinkResult.AlreadyLinked(license) else LinkResult.AlreadyClaimed
            }
            val license = licenses.create(scope, purchase.productId, holderDiscordId, source, expiresAt)
            val stored = links.insert(scope, purchase.payment, purchase.buyerRef, purchase.productId, license.id, expiresAt)
            check(stored is PurchaseInsert.Inserted) { "A payment held under its own lock was claimed by another transaction" }
            LinkResult.Linked(license)
        }
    }

    private fun serialise(scope: AuditScope, key: String) {
        scope.tx.exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(160) to key)) { it.next() }
    }

    private companion object {
        val ACTOR = Actor.System("marketplace")
        val REASON = checkNotNull(Reason.parse("marketplace purchase linked"))
    }
}
