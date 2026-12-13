package gg.aquatic.bot.reconcile

import java.time.Instant

object DesiredRoles {
    /** Every role the bot may add or remove: all product roles, the customer role and retired roles (never desired, so removed). */
    fun managed(state: RoleState, customerRoleId: Long?): Set<Long> =
        buildSet {
            state.products.values.forEach { role -> if (role != null) add(role) }
            if (customerRoleId != null) add(customerRoleId)
            addAll(state.retired)
        }

    /**
     * Roles [userId] should hold at [now]. A license grants its holder and the users it is shared with;
     * a block on the holder also withholds the grant from those users, a block on one of them only from them.
     */
    fun desired(userId: Long, state: RoleState, now: Instant, customerRoleId: Long?): Set<Long> {
        val roles = mutableSetOf<Long>()
        for ((license, isHolder) in state.licensesOf(userId)) {
            if (!license.grants(now)) continue
            val productId = license.productId
            if (state.isBlocked(license.holderDiscordId, productId)) continue
            if (!isHolder && state.isBlocked(userId, productId)) continue
            state.products[productId]?.let(roles::add)
            if (customerRoleId != null) roles.add(customerRoleId)
        }
        return roles
    }
}
