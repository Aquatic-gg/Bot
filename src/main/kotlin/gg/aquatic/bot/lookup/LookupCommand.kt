package gg.aquatic.bot.lookup

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData

/** Staff view of one member's licenses, subusers, punishments and tickets, read through [UserLookup] so the access is audited. Always ephemeral. */
class LookupCommand(private val lookup: UserLookup) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("lookup", "Shows a member's licenses, subusers, punishments and tickets").addSubcommands(
            SubcommandData("user", "Everything the bot holds about a member")
                .addOption(OptionType.USER, "user", "The member", true),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        // The read may take longer than Discord's 3 second window.
        event.deferReply(true).await()
        val target = event.getOption("user")?.asUser
        val member = event.member
        if (target == null || member == null) {
            event.hook.sendMessage("Missing or unknown option.").await()
            return
        }
        val profile = lookup.profile(Actor.Staff(member.idLong), member.roles.mapTo(mutableSetOf()) { it.idLong }, target.idLong, PATH)
        event.hook.sendMessageEmbeds(LookupEmbed.of(profile)).setAllowedMentions(emptySet()).await()
    }

    private companion object {
        const val PATH = "/lookup user"
    }
}
