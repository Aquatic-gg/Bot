package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Maps command names to handlers; a failing handler answers the user instead of leaving the interaction to time out. */
class CommandRegistry {
    private val logger = LoggerFactory.getLogger(CommandRegistry::class.java)
    private val commands = ConcurrentHashMap<String, SlashCommand>()

    /** The buttons that go with the commands; the Discord service routes every button click here. */
    val buttons = ButtonRegistry()

    /** The select menus that go with the commands; the Discord service routes every string select submission here. */
    val selects = SelectRegistry()

    /** The modals that go with the commands; the Discord service routes every modal submission here. */
    val modals = ModalRegistry()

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

    /** Answers an autocomplete request with at most 25 choices; a failing handler answers with none, never a timeout. */
    suspend fun complete(event: CommandAutoCompleteInteractionEvent) {
        val choices = try {
            commands[event.name]?.complete(event).orEmpty().take(OptionData.MAX_CHOICES)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Autocomplete for /{} failed", event.name, failure)
            emptyList()
        }
        event.replyChoices(choices).queue()
    }

    private fun reply(event: SlashCommandInteractionEvent, message: String) {
        if (event.isAcknowledged) {
            event.hook.sendMessage(message).setEphemeral(true).queue()
        } else {
            event.reply(message).setEphemeral(true).queue()
        }
    }
}
