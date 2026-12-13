package gg.aquatic.bot.command

import dev.minn.jda.ktx.coroutines.await
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

/**
 * Who counts as staff, in one place. Discord's default permissions only hide a command and a guild can override them,
 * so every staff command also checks [requireStaff] when it runs.
 */
object StaffGate {
    private val REQUIRED = Permission.MANAGE_SERVER

    /** Makes a command guild-only and hidden from members without the staff permission. */
    fun restrict(data: SlashCommandData): SlashCommandData = data
        .setContexts(InteractionContextType.GUILD)
        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(REQUIRED))

    /** Whether the member holds the staff permission, for a click or a message that is not a command. */
    fun isStaff(member: Member?): Boolean = member?.hasPermission(REQUIRED) == true

    /** True for staff; otherwise answers privately and returns false, and the command must stop. */
    suspend fun requireStaff(event: SlashCommandInteractionEvent): Boolean {
        if (isStaff(event.member)) return true
        event.reply("You do not have permission to use this command.").setEphemeral(true).await()
        return false
    }
}
