package gg.aquatic.bot.product

import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role

/**
 * Which roles a product may be tied to. A product role is handed out and taken away by the bot, so it must never be a role
 * staff cannot safely lose: @everyone, an integration's role, one above the bot, or one in [protectedRoleIds] (the customer role).
 * It must also never be one that carries moderation power, since every license would then grant that power and the sweep
 * would strip it from staff: the invoker needs Manage Roles and rank above the role, and the role holds no such permission.
 */
class RoleGuard(private val protectedRoleIds: Set<Long> = emptySet()) {
    /** The reason [role] cannot be a product role when [invoker] picks it, or null when it can. */
    fun problem(role: Role, self: Member, invoker: Member): String? = when {
        role.isPublicRole -> "The @everyone role cannot be a product role."
        role.isManaged -> "A role managed by an integration cannot be a product role."
        role.idLong in protectedRoleIds -> "That role is reserved by the bot and cannot be a product role."
        !self.canInteract(role) -> "The bot cannot manage that role: move the bot's role above it."
        !invoker.hasPermission(Permission.MANAGE_ROLES) -> "You need the Manage Roles permission to tie a role to a product."
        !invoker.canInteract(role) -> "That role is not below your highest role, so you cannot tie it to a product."
        carriesDangerousPermission(role) -> "A role with administrator, management or moderation permissions cannot be a product role."
        else -> null
    }

    companion object {
        /** Whether [role] holds a permission that a product or ping role must never carry. */
        fun carriesDangerousPermission(role: Role): Boolean = role.permissions.any { it in DANGEROUS }

        private val DANGEROUS: Set<Permission> = Permission.entries.filterTo(mutableSetOf()) { "MANAGE" in it.name } + setOf(
            Permission.ADMINISTRATOR,
            Permission.KICK_MEMBERS,
            Permission.BAN_MEMBERS,
            Permission.MODERATE_MEMBERS,
            Permission.MESSAGE_MENTION_EVERYONE,
        )
    }
}
