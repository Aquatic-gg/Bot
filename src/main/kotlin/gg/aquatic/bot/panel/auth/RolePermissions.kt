package gg.aquatic.bot.panel.auth

class RolePermissions(private val byRole: Map<Long, Set<Permission>>) {
    /** Union of the permissions of every role in [roleIds]; empty means the member is not staff. */
    fun permissionsFor(roleIds: Collection<Long>): Set<Permission> =
        roleIds.flatMapTo(mutableSetOf()) { byRole[it].orEmpty() }
}
