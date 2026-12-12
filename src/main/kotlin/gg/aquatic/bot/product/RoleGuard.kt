package gg.aquatic.bot.product

import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role

/**
 * Which roles a product may be tied to. A product role is handed out and taken away by the bot, so it must never be a role
 * staff cannot safely lose: @everyone, an integration's role, one above the bot, or one in [protectedRoleIds] (the customer role).
 */
class RoleGuard(private val protectedRoleIds: Set<Long> = emptySet()) {
    /** The reason [role] cannot be a product role, or null when it can. */
    fun problem(role: Role, self: Member): String? = when {
        role.isPublicRole -> "The @everyone role cannot be a product role."
        role.isManaged -> "A role managed by an integration cannot be a product role."
        role.idLong in protectedRoleIds -> "That role is reserved by the bot and cannot be a product role."
        !self.canInteract(role) -> "The bot cannot manage that role: move the bot's role above it."
        else -> null
    }
}
