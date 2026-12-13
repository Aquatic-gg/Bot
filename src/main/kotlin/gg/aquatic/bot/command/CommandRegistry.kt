package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Maps command names to handlers; a failing handler answers the user instead of leaving the interaction to time out. */
class CommandRegistry {
    private val logger = LoggerFactory.getLogger(CommandRegistry::class.java)
    private val commands = ConcurrentHashMap<String, SlashCommand>()

    /** The buttons that go with the commands; the Discord service routes every button click here. */
    val buttons = ButtonRegistry()

    fun register(command: SlashCommand) {
        val name = command.data.name
        require(commands.putIfAbsent(name, command) == null) { "Slash command /$name is registered twice" }
    }

    fun definitions(): List<SlashCommandData> = commands.values.map { it.data }

    suspend fun dispatch(event: SlashCommandInteractionEvent) {
        val command = commands[event.name]
        if (command == null) {
            logger.warn("No handler for slash command /{}", event.name)
            reply(event, "That command is not available.")
            return
        }
        try {
            command.execute(event)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Slash command /{} failed", event.name, failure)
            reply(event, "Something went wrong running that command.")
        }
    }

    private fun reply(event: SlashCommandInteractionEvent, message: String) {
        if (event.isAcknowledged) {
            event.hook.sendMessage(message).setEphemeral(true).queue()
        } else {
            event.reply(message).setEphemeral(true).queue()
        }
    }
}
