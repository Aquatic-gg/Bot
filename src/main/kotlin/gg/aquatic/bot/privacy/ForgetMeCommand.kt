package gg.aquatic.bot.privacy

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SlashCommand
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import org.slf4j.LoggerFactory

internal class ForgetMeCommand(
    private val guildId: Long,
    private val request: suspend (Long) -> Long,
) : SlashCommand {
    override val data: SlashCommandData = Commands.slash("forgetme", "Request erasure of my bot data after staff review")
        .setContexts(InteractionContextType.GUILD)

    override suspend fun execute(event: SlashCommandInteractionEvent) = event.privateAnswer(guildId) {
        val number = request(event.user.idLong)
        "Your request is #$number. Share it privately with staff. It expires 24 hours after the first request. " +
            "Active licenses, sharing or open cases can delay erasure. Staff must review before confirming. " +
            "Erasure cannot be undone. Past payments cannot be claimed again. Enforcement and audit records " +
            "can remain. Discord messages and downloaded copies are separate."
    }
}

internal suspend fun SlashCommandInteractionEvent.privateAnswer(guildId: Long, answer: suspend () -> String) {
    deferReply(true).await()
    val message = try {
        if (guild?.idLong == guildId && member != null) answer() else "Use this command in the community server."
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        LoggerFactory.getLogger(ForgetMeCommand::class.java).warn("Erasure command failed ({})", failure.javaClass.simpleName)
        "The result could not be confirmed. Ask staff to check the request before trying again."
    }
    hook.sendMessage(message).setEphemeral(true).setAllowedMentions(emptyList()).await()
}
