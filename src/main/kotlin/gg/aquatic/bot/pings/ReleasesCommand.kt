package gg.aquatic.bot.pings

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

/** `/releases`: opens the member's own ping menu, visible to them only. Open to every member. */
class ReleasesCommand(private val roles: PingRoles) : SlashCommand {
    override val data: SlashCommandData = Commands.slash("releases", "Choose which products ping you when they release")
        .setContexts(InteractionContextType.GUILD)

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        event.deferReply(true).await()
        event.hook.sendMessage(PingMenuView.create(roles.menu(event.user.idLong))).await()
    }
}
