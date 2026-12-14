package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * What staff do to licenses by hand. Each action is one audited write under the license row locks; the follow-up (role
 * reconcile, notices to subusers) runs after it has committed. A manual license is a license like a marketplace one:
 * with an expiry it is picked up by the expiry sweep, and its warnings and grace work the same.
 */
class LicenseService(
    private val audited: AuditedTransactions,
    private val licenses: LicenseStore,
    private val policies: AccessPolicyStore,
    private val cascade: LicenseCascade,
    private val clock: Clock,
) {
    /** Gives [holder] a license of [productId], expiring after [duration] or never when it is null. */
    suspend fun grant(actor: Actor, reason: Reason, productId: Long, holder: Long, duration: Duration?): LicenseResult =
        audited.write(actor, reason) { scope ->
            if (isSelf(actor, holder)) return@write unchanged(scope, LicenseResult.SelfAction)
            grantIn(scope, productId, holder, LicenseSource.MANUAL, duration?.let { clock.instant().plus(it) })
        }

    /**
     * The grant inside the caller's audited write: locks the product, refuses a holder who already has a granting license of it
     * ([LicenseResult.AlreadyGranting], nothing written) and otherwise creates the license of [source] expiring at [expiresAt].
     */
    internal fun grantIn(scope: AuditScope, productId: Long, holder: Long, source: LicenseSource, expiresAt: Instant?): LicenseResult {
        if (!lockProduct(scope, productId)) return unchanged(scope, LicenseResult.UnknownProduct)
        val grace = policies.of(scope.tx, productId).grace
        if (licenses.lockOf(scope, holder, productId).any { it.grants(clock.instant(), grace) }) {
            return unchanged(scope, LicenseResult.AlreadyGranting)
        }
        return LicenseResult.Granted(licenses.create(scope, productId, holder, source, expiresAt))
    }

    /**
     * Revokes every license [holder] has of [productId] that staff have not revoked yet: status REVOKED and staff-suspended,
     * so no marketplace sync brings it back, and the subuser grants behind it end.
     */
    suspend fun revoke(actor: Actor, reason: Reason, productId: Long, holder: Long): LicenseResult =
        audited.write(actor, reason) { scope ->
            val targets = licenses.lockOf(scope, holder, productId).filterNot { it.status == LicenseStatus.REVOKED && it.staffSuspended }
            if (targets.isEmpty()) return@write unchanged(scope, LicenseResult.NothingToRevoke)
            var subusers = 0
            targets.forEach { before ->
                licenses.revoke(scope, before.id)
                subusers += cascade.end(scope, before)
            }
            LicenseResult.Revoked(targets.size, subusers)
        }

    /**
     * Moves the expiry of [holder]'s latest active license of [productId] [duration] on, counted from its expiry or from
     * now when it has already passed. Warnings re-arm by themselves: they are keyed on the expiry.
     */
    suspend fun extend(actor: Actor, reason: Reason, productId: Long, holder: Long, duration: Duration): LicenseResult =
        audited.write(actor, reason) { scope ->
            if (isSelf(actor, holder)) return@write unchanged(scope, LicenseResult.SelfAction)
            val license = licenses.lockOf(scope, holder, productId).lastOrNull { it.status == LicenseStatus.ACTIVE && !it.staffSuspended }
                ?: return@write unchanged(scope, LicenseResult.NoLicense)
            val current = license.expiresAt ?: return@write unchanged(scope, LicenseResult.NoExpiry)
            val next = maxOf(clock.instant(), current).plus(duration)
            licenses.setExpiry(scope, license.id, next)
            LicenseResult.Extended(license.id, next)
        }

    /** Changes the access policy of [productId] with the product row locked, so two staff members' edits take turns. */
    suspend fun setPolicy(actor: Actor, reason: Reason, productId: Long, patch: AccessPolicyPatch): AccessPolicyChange =
        audited.write(actor, reason) { scope ->
            if (!lockProduct(scope, productId)) {
                scope.noChange()
                return@write AccessPolicyChange.MissingProduct
            }
            policies.set(scope, productId, patch.applyTo(policies.of(scope.tx, productId)))
        }

    private fun lockProduct(scope: AuditScope, productId: Long): Boolean = scope.tx.run {
        ProductTable.selectAll().where { ProductTable.id eq productId }.forUpdate().any()
    }

    private fun isSelf(actor: Actor, holder: Long): Boolean = actor is Actor.Staff && actor.discordUserId == holder

    private fun unchanged(scope: AuditScope, result: LicenseResult): LicenseResult {
        scope.noChange()
        return result
    }
}
