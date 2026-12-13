package gg.aquatic.bot.license

import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.product.ProductQueries
import gg.aquatic.bot.product.ProductRoleListener
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.product.RetiredRoleTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

/**
 * The per-product [AccessPolicy]. Reads run in the caller's transaction; [set] takes the [AuditScope] of its caller, so
 * it commits with its audit entry. A subuser role a product gives up is recorded as retired in the same transaction, so
 * the bot still takes it from its holders if the follow-up is lost; the change is also passed to [roleListener] once the
 * write has committed.
 */
class AccessPolicyStore(
    private val roleListener: ProductRoleListener = ProductRoleListener.None,
) {
    /** The stored policy of [productId], or the defaults when it has none. */
    fun of(tx: JdbcTransaction, productId: Long): AccessPolicy =
        tx.run { AccessPolicyTable.selectAll().where { AccessPolicyTable.productId eq productId }.singleOrNull()?.toPolicy() }
            ?: AccessPolicy()

    /** Stored policies by product id; a product missing from the map has the defaults. */
    fun all(tx: JdbcTransaction): Map<Long, AccessPolicy> =
        tx.run { AccessPolicyTable.selectAll().associate { it[AccessPolicyTable.productId] to it.toPolicy() } }

    /** Locks the product row, so two policy writes of one product and a rename of its role take turns. */
    fun set(scope: AuditScope, productId: Long, policy: AccessPolicy): AccessPolicyChange = scope.tx.run {
        val product = ProductTable.selectAll().where { ProductTable.id eq productId }.forUpdate().singleOrNull()
        if (product == null) {
            scope.noChange()
            return@run AccessPolicyChange.MissingProduct
        }
        val before = of(this, productId)
        if (before == policy) {
            scope.noChange()
            return@run AccessPolicyChange.Unchanged(before)
        }
        val newRole = policy.subuserRoleId
        if (newRole != null && newRole != before.subuserRoleId && roleTaken(productId, newRole)) {
            scope.noChange()
            return@run AccessPolicyChange.RoleTaken(newRole)
        }
        AccessPolicyTable.upsert(AccessPolicyTable.productId) {
            it[AccessPolicyTable.productId] = productId
            it[graceHours] = policy.graceHours
            it[subuserRoleId] = policy.subuserRoleId
            it[subuserLimit] = policy.subuserLimit
            it[swapLimit] = policy.swapLimit
            it[swapWindowDays] = policy.swapWindowDays
        }
        val changed = policy.fields().filter { (key, value) -> before.fields()[key] != value }
        scope.record(
            SET,
            AuditTarget(AuditTargetKind.PRODUCT, productId),
            Snapshot(before.fields().filterKeys { it in changed }),
            Snapshot(changed),
        )
        if (before.subuserRoleId != newRole) {
            before.subuserRoleId?.let { old -> RetiredRoleTable.insertIgnore { it[roleId] = old } }
            newRole?.let { ProductQueries.forgetRetired(this, it) }
            scope.afterCommit { roleListener.roleChanged(productId, before.subuserRoleId) }
        }
        AccessPolicyChange.Changed(policy)
    }

    private fun JdbcTransaction.roleTaken(productId: Long, roleId: Long): Boolean =
        !ProductTable.selectAll().where { ProductTable.discordRoleId eq roleId }.limit(1).empty() ||
            !AccessPolicyTable.selectAll()
                .where { (AccessPolicyTable.subuserRoleId eq roleId) and (AccessPolicyTable.productId neq productId) }
                .limit(1).empty()

    private fun ResultRow.toPolicy() = AccessPolicy(
        graceHours = this[AccessPolicyTable.graceHours],
        subuserRoleId = this[AccessPolicyTable.subuserRoleId],
        subuserLimit = this[AccessPolicyTable.subuserLimit],
        swapLimit = this[AccessPolicyTable.swapLimit],
        swapWindowDays = this[AccessPolicyTable.swapWindowDays],
    )

    private fun AccessPolicy.fields(): Map<String, String?> = mapOf(
        "grace_hours" to graceHours.toString(),
        "subuser_role" to subuserRoleId?.toString(),
        "subuser_limit" to subuserLimit.toString(),
        "swap_limit" to swapLimit.toString(),
        "swap_window_days" to swapWindowDays.toString(),
    )

    private companion object {
        val SET = AuditAction("product.set_access_policy")
    }
}
