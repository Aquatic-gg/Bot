package gg.aquatic.bot.reconcile

import java.time.Duration
import java.time.Instant

object DesiredRoles {
    /** Every role the bot may add or remove: all product and subuser roles, the customer role and retired roles (never desired, so removed). */
    fun managed(state: RoleState, customerRoleId: Long?): Set<Long> =
        buildSet {
            state.products.values.forEach { role -> if (role != null) add(role) }
            addAll(state.subuserRoles.values)
            if (customerRoleId != null) add(customerRoleId)
            addAll(state.retired)
        }

    /**
     * Roles [userId] should hold at [now]. A license grants its holder the product role and the customer role, and
     * the users it is shared with only the product's subuser role; it grants for the product's grace after its expiry.
     * A block on the holder also withholds the grant from those users, a block on one of them only from them.
     */
    fun desired(userId: Long, state: RoleState, now: Instant, customerRoleId: Long?): Set<Long> {
        val roles = mutableSetOf<Long>()
        for ((license, isHolder) in state.licensesOf(userId)) {
            val productId = license.productId
            if (!license.grants(now, state.grace[productId] ?: Duration.ZERO)) continue
            if (state.isBlocked(license.holderDiscordId, productId)) continue
            if (!isHolder && state.isBlocked(userId, productId)) continue
            if (isHolder) {
                state.products[productId]?.let(roles::add)
                if (customerRoleId != null) roles.add(customerRoleId)
            } else {
                state.subuserRoles[productId]?.let(roles::add)
            }
        }
        return roles
    }
}
