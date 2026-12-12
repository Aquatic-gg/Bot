package gg.aquatic.bot.reconcile

/** The reconciler's only way to Discord. Calls suspend and are never made inside a database transaction. */
interface GuildRoleGateway {
    /** Role ids [userId] holds, or null when the user is not in the guild. Other failures are thrown. */
    suspend fun rolesOf(userId: Long): Set<Long>?

    suspend fun add(userId: Long, roleId: Long, reason: String): RoleChangeResult

    suspend fun remove(userId: Long, roleId: Long, reason: String): RoleChangeResult

    /** Ids of every member holding at least one of [roleIds]. */
    suspend fun membersWithAnyRole(roleIds: Set<Long>): Set<Long>
}
