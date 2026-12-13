package gg.aquatic.bot.discord

import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.punishment.PunishStanding
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.User

/** The one place Discord's members become a [PunishStanding], whether they come from an interaction or from REST. */
object JdaPunishStandings {
    /** [target] is null when the user is not in the server; [self] is the bot's own member. */
    fun of(invoker: Member, target: Member?, user: User, self: Member?): PunishStanding = PunishStanding(
        targetIsBot = user.isBot,
        targetInGuild = target != null,
        targetIsAdmin = target?.hasPermission(Permission.ADMINISTRATOR) == true,
        targetIsStaff = StaffGate.isStaff(target),
        invokerIsAdmin = invoker.hasPermission(Permission.ADMINISTRATOR),
        invokerOutranks = target != null && invoker.canInteract(target),
        botOutranks = target != null && self?.canInteract(target) == true,
    )
}
