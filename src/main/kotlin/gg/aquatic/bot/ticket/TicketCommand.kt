package gg.aquatic.bot.ticket

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.utils.FileUpload
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/** Staff tools for tickets. Every answer is private and mentions nobody. */
class TicketCommand(
    private val service: TicketService,
    private val store: TicketStore,
    private val transcripts: TranscriptStore,
    private val clock: Clock = Clock.systemUTC(),
) : SlashCommand {
    private val logger = LoggerFactory.getLogger(TicketCommand::class.java)

    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("ticket", "Support tickets").addSubcommands(
            SubcommandData("panel", "Posts the open-a-ticket button in the ticket channel"),
            SubcommandData("stats", "Ticket counts and first reply times").addOptions(
                OptionData(OptionType.INTEGER, DAYS, "Days to look back, 1 to $MAX_DAYS (default $DEFAULT_DAYS)").setRequiredRange(1, MAX_DAYS.toLong()),
            ),
            SubcommandData("transcript", "Sends the stored transcript of a ticket").addOptions(
                OptionData(OptionType.INTEGER, ID, "The ticket number", true).setMinValue(1),
            ),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        event.deferReply(true).await()
        val id = if (event.subcommandName == "transcript") event.getOption(ID)?.asLong else null
        if (id == null || id < 1) return respond(event, null)
        val reservation = transcripts.reserve(id)
        if (reservation == null) {
            event.hook.sendMessage("Ticket #$id is busy. Please try again later.").setAllowedMentions(emptyList()).await()
            return
        }
        reservation.use { respond(event, id) }
    }

    private suspend fun respond(event: SlashCommandInteractionEvent, transcriptId: Long?) {
        val action = try {
            answer(event, transcriptId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("The ticket command {} failed ({})", event.subcommandName, failure.javaClass.simpleName)
            Answer("Something went wrong. Please try again.")
        }
        val message = event.hook.sendMessage(action.text).setAllowedMentions(emptyList())
        if (action.file == null) {
            message.await()
            return
        }
        currentCoroutineContext().ensureActive()
        // Cancellation cannot retract an attachment already submitted to Discord.
        withContext(NonCancellable) {
            FileUpload.fromData(action.file.toByteArray(Charsets.UTF_8), "ticket-${action.fileId}.txt").use {
                message.addFiles(it).await()
            }
        }
    }

    private class Answer(val text: String, val file: String? = null, val fileId: Long = 0)

    private suspend fun answer(event: SlashCommandInteractionEvent, transcriptId: Long?): Answer = when (event.subcommandName) {
        "panel" -> {
            service.panel()
            Answer("Posted the ticket panel in the ticket channel.")
        }
        "stats" -> stats(event.getOption(DAYS)?.asLong ?: DEFAULT_DAYS.toLong())
        "transcript" -> transcript(transcriptId)
        else -> Answer("Unknown command.")
    }

    private suspend fun stats(days: Long): Answer {
        if (days !in 1..MAX_DAYS) return Answer("Days must be from 1 to $MAX_DAYS.")
        val figures = store.stats(clock.instant().minus(Duration.ofDays(days)))
        return Answer(TicketStatsFormatter.format(figures, days.toInt()))
    }

    private suspend fun transcript(id: Long?): Answer {
        if (id == null || id < 1) return Answer("Give the ticket number.")
        val ticket = store.find(id) ?: return Answer("There is no ticket #$id.")
        val body = transcripts.body(id)
            ?: return Answer("Ticket #$id has no stored transcript: it is not closed yet, or the retention period has passed.")
        return Answer("Transcript of ticket #${ticket.id}.", body, ticket.id)
    }

    private companion object {
        const val DAYS = "days"
        const val ID = "id"
        const val DEFAULT_DAYS = 30
        const val MAX_DAYS = 365
    }
}
