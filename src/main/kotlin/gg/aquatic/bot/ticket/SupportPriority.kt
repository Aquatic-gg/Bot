package gg.aquatic.bot.ticket

import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.reconcile.SubuserGrants
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.time.Instant

/** Ranks a ticket by the opener's licenses of the product the ticket is about: holders and subusers come first. */
class SupportPriority(
    private val licenses: LicenseStore,
    private val grants: SubuserGrants,
    private val policies: AccessPolicyStore,
) {
    /** Reads inside the caller's transaction, so the answer and the ticket it ranks share one view of the licenses. */
    fun of(tx: JdbcTransaction, userId: Long, productId: Long, now: Instant): PriorityResult {
        val shared = grants.of(userId).map { it.licenseId }
        val ofProduct = licenses.relevantTo(tx, userId, shared).filter { it.productId == productId }
        if (ofProduct.isEmpty()) return PriorityResult(TicketPriority.NORMAL, licenseInactive = false)
        val grace = policies.of(tx, productId).grace
        return if (ofProduct.any { it.grants(now, grace) }) {
            PriorityResult(TicketPriority.BUYER, licenseInactive = false)
        } else {
            PriorityResult(TicketPriority.NORMAL, licenseInactive = true)
        }
    }
}
