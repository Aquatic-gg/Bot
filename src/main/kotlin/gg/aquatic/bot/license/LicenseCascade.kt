package gg.aquatic.bot.license

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.subuser.SubuserEndKind
import gg.aquatic.bot.subuser.SubuserGrantStore
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * What follows a license that stops granting for good (a staff revocation, or a marketplace revocation or refund): the
 * subuser grants behind it end, those subusers are told and reconciled, and [inactive] hears of it once. Every path that
 * ends a license this way calls [end], so they cannot drift apart.
 */
class LicenseCascade(
    private val grants: SubuserGrantStore,
    private val policies: AccessPolicyStore,
    private val dms: DirectMessages,
    private val trigger: ReconcileTrigger,
    private val inactive: LicenseInactiveListener,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(LicenseCascade::class.java)

    /**
     * Ends the grants of [before], the license as it was before the caller changed it and read under its row lock, and
     * returns how many subusers lost access. The notices and the listener run once the caller's write has committed;
     * the listener only when [before] was still granting, so a license that had already stopped is not announced twice.
     */
    fun end(scope: AuditScope, before: License): Int {
        val grace = policies.of(scope.tx, before.productId).grace
        val wasGranting = before.grants(clock.instant(), grace)
        val ended = grants.endAll(scope, before.id, SubuserEndKind.LICENSE_ENDED)
        val product = scope.tx.run {
            ProductTable.selectAll().where { ProductTable.id eq before.productId }.singleOrNull()?.get(ProductTable.name)
        } ?: "your product"
        scope.afterCommit {
            ended.forEach { trigger.enqueue(it) }
            ended.forEach { tell(before.id, it, "Your shared access to $product ended because the license behind it was revoked or refunded.") }
            if (wasGranting) notify(before)
        }
        return ended.size
    }

    private suspend fun tell(licenseId: Long, user: Long, text: String) {
        when (val result = dms.send(user, text)) {
            DirectMessageResult.Sent -> Unit
            DirectMessageResult.Closed -> logger.debug("A notice about license {} was not delivered: the member's DMs are closed", licenseId)
            is DirectMessageResult.Failed -> logger.warn("A notice about license {} was not delivered: {}", licenseId, result.reason)
        }
    }

    private suspend fun notify(license: License) {
        try {
            inactive.inactive(license.id, license.holderDiscordId, license.productId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("The inactive-license listener failed for license {}", license.id, failure)
        }
    }
}
