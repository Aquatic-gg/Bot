package gg.aquatic.bot.paste

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.command.ButtonHandler
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.privacy.MemberOperations
import kotlinx.coroutines.sync.Semaphore
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

internal class PasteCommand(
    private val guildId: Long,
    private val operations: MemberOperations,
    private val drafts: PasteDrafts,
    private val fetch: suspend (TextSource.Attachment) -> AnalysisInput?,
    private val publish: suspend (String) -> PasteResult,
) : SlashCommand, ButtonHandler {
    private val downloads = Semaphore(2)
    override val prefix = "paste"
    override val data: SlashCommandData = Commands.slash("paste", "Prepare a text file privately before sharing it publicly")
        .setContexts(InteractionContextType.GUILD)
        .addOption(OptionType.ATTACHMENT, "attachment", "A .txt or .log file without sensitive data, up to 128 KiB", true)

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        event.deferReply(true).await()
        val file = event.getOption("attachment")?.asAttachment
        val token = if (file != null && event.guild?.idLong == guildId) {
            prepare(event.user.idLong, TextSource.Attachment(file.fileName, file.size.toLong(), file.url))
        } else null
        if (token == null) {
            event.hook.editOriginalComponents(TextDisplay.of(
                "Could not prepare a paste. Try a complete UTF-8 .txt or .log file up to 128 KiB, or try again later.",
            )).useComponentsV2().await()
            return
        }
        event.hook.editOriginalComponents(
            TextDisplay.of(
                "## Share publicly on pastes.dev?\n" +
                    "Anyone with the link can read the paste for **90 days**. The bot cannot delete it. " +
                    "Automatic redaction can miss secrets and personal information. " +
                    "Only publish if you checked the original file and it is safe to share.\n" +
                    "Nothing has been uploaded to pastes.dev. This confirmation expires in two minutes.",
            ),
            ActionRow.of(
                Button.danger("$prefix:publish:$token", "Publish publicly"),
                Button.secondary("$prefix:cancel:$token", "Cancel"),
            ),
        ).useComponentsV2().setAllowedMentions(emptyList()).await()
    }

    internal suspend fun prepare(user: Long, file: TextSource.Attachment): String? {
        if (!downloads.tryAcquire()) return null
        try {
            return operations.enter(user)?.use {
                PasteText.read(file, fetch)?.let { drafts.offer(user, it) }
            }
        } finally {
            downloads.release()
        }
    }

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        event.deferReply(true).await()
        val message = decide(event.guild?.idLong, event.user.idLong, payload)
        event.hook.editOriginalComponents(TextDisplay.of(message)).useComponentsV2().setAllowedMentions(emptyList()).await()
    }

    internal suspend fun decide(guild: Long?, user: Long, payload: String): String {
        val action = payload.substringBefore(':')
        if (guild != guildId || (action != "publish" && action != "cancel")) return INVALID
        val permit = operations.enter(user) ?: return INVALID
        return permit.use {
            val text = drafts.consume(user, payload.substringAfter(':')) ?: return INVALID
            if (action == "cancel") return "Cancelled. Nothing was published."
            when (val result = publish(text)) {
                is PasteResult.Published -> "Public paste (90 days) · <https://pastes.dev/${result.key}>"
                PasteResult.RateLimited -> "Pastes.dev declined the upload due to rate limits. Please try /paste again later."
                PasteResult.Rejected -> "Pastes.dev rejected the upload. Check the file before starting a new /paste."
                PasteResult.Unconfirmed -> "Publication could not be confirmed. The paste may already be public."
            }
        }
    }

    private companion object {
        const val INVALID = "This confirmation is unavailable, expired or already used."
    }
}
