package gg.aquatic.bot.reconcile

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** A guild in memory: [members] maps each member to the roles they hold; a user not in it is not a member. */
class FakeGuildRoleGateway(members: Map<Long, Set<Long>> = emptyMap()) : GuildRoleGateway {
    val members = ConcurrentHashMap<Long, Set<Long>>(members)
    val calls = CopyOnWriteArrayList<String>()
    val failingReads = ConcurrentHashMap.newKeySet<Long>()
    val dangerous = ConcurrentHashMap.newKeySet<Long>()
    val results = ConcurrentHashMap<String, RoleChangeResult>()

    override suspend fun rolesOf(userId: Long): Set<Long>? {
        calls += "read $userId"
        check(userId !in failingReads) { "Discord failed for $userId" }
        return members[userId]
    }

    override suspend fun add(userId: Long, roleId: Long, reason: String): RoleChangeResult = change(userId, roleId, "add") { it + roleId }

    override suspend fun remove(userId: Long, roleId: Long, reason: String): RoleChangeResult = change(userId, roleId, "remove") { it - roleId }

    override suspend fun dangerousRoles(roleIds: Set<Long>): Set<Long> = roleIds.filterTo(mutableSetOf()) { it in dangerous }

    override suspend fun membersWithAnyRole(roleIds: Set<Long>): Set<Long> =
        members.filterValues { roles -> roles.any { it in roleIds } }.keys

    fun changes(): List<String> = calls.filterNot { it.startsWith("read") }

    private fun change(userId: Long, roleId: Long, verb: String, apply: (Set<Long>) -> Set<Long>): RoleChangeResult {
        val key = "$verb $userId $roleId"
        calls += key
        val forced = results[key]
        if (forced != null) return forced
        // Discord applies one role change atomically; a read-then-write here lost a concurrent change of the same member.
        members.computeIfPresent(userId) { _, current -> apply(current) } ?: return RoleChangeResult.NotMember
        return RoleChangeResult.Applied
    }
}
