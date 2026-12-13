package gg.aquatic.bot.reconcile

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.discord.GuildMemberRoles
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.product.RoleGuard
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.UserSnowflake
import java.util.function.Predicate

/**
 * [GuildRoleGateway] over JDA. Every request is awaited, never completed, so no thread blocks on Discord.
 * [guild] is read per call because the connection is made after the application is composed.
 */
class JdaGuildRoleGateway(private val guild: () -> Guild?) : GuildRoleGateway {
    override suspend fun rolesOf(userId: Long): Set<Long>? =
        when (val roles = GuildMemberRoles.read(requireGuild(), userId)) {
            is MemberRoles.Member -> roles.roleIds
            MemberRoles.NotMember -> null
            MemberRoles.Unavailable -> throw IllegalStateException("The roles of user $userId could not be read from Discord")
        }

    override suspend fun add(userId: Long, roleId: Long, reason: String): RoleChangeResult = change(roleId) { current, role ->
        current.addRoleToMember(UserSnowflake.fromId(userId), role).reason(reason).await()
    }

    override suspend fun remove(userId: Long, roleId: Long, reason: String): RoleChangeResult = change(roleId) { current, role ->
        current.removeRoleFromMember(UserSnowflake.fromId(userId), role).reason(reason).await()
    }

    override suspend fun dangerousRoles(roleIds: Set<Long>): Set<Long> {
        val current = guild() ?: return emptySet()
        return roleIds.filterTo(mutableSetOf()) { id -> current.getRoleById(id)?.let(RoleGuard::carriesDangerousPermission) == true }
    }

    override suspend fun membersWithAnyRole(roleIds: Set<Long>): Set<Long> {
        if (roleIds.isEmpty()) return emptySet()
        return requireGuild().findMembers(holdsAny(roleIds)).await().mapTo(mutableSetOf()) { it.idLong }
    }

    private suspend fun change(roleId: Long, request: suspend (Guild, Role) -> Unit): RoleChangeResult {
        val current = guild() ?: return RoleChangeResult.Failed("the bot is not connected to the guild")
        val role = current.getRoleById(roleId) ?: return RoleChangeResult.Failed("role $roleId does not exist in the guild")
        return try {
            request(current, role)
            RoleChangeResult.Applied
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            RoleErrors.map(failure)
        }
    }

    private fun requireGuild(): Guild = guild() ?: throw IllegalStateException("The bot is not connected to the guild")

    internal companion object {
        /** JDA's own role search returns members holding all the roles given, which is not what a managed-role sweep needs. */
        fun holdsAny(roleIds: Set<Long>): Predicate<Member> = Predicate { member -> member.roles.any { it.idLong in roleIds } }
    }
}
