package gg.aquatic.bot.command

import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

/** One guild slash command. Register it in [CommandRegistry]; [data] is what Discord is told, [execute] what runs. */
interface SlashCommand {
    val data: SlashCommandData

    /** Must answer or acknowledge the interaction within Discord's 3 second window. */
    suspend fun execute(event: SlashCommandInteractionEvent)
}
