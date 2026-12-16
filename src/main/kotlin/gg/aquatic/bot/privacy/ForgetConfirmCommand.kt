package gg.aquatic.bot.privacy

import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData

internal class ForgetConfirmCommand(
    private val guildId: Long,
    private val subjectOf: suspend (Long) -> Long?,
    private val confirm: suspend (Long, Long, Boolean) -> ErasureResult,
    private val removeTranscript: suspend (Long, Long) -> Boolean,
) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("forget-confirm", "Confirm a reviewed erasure").addSubcommands(
            SubcommandData("request", "Permanently erase the requesting member's bot data").addOptions(
                OptionData(OptionType.INTEGER, "id", "The number returned by /forgetme", true).setMinValue(1),
                OptionData(OptionType.USER, "member", "The member who requested erasure", true),
                OptionData(OptionType.BOOLEAN, "reviewed", "I verified the request and reviewed legacy transcripts and external copies", true),
            ),
            SubcommandData("transcript", "Permanently remove a whole transcript after manual review").addOptions(
                OptionData(OptionType.INTEGER, "id", "The closed ticket number", true).setMinValue(1),
                OptionData(OptionType.BOOLEAN, "reviewed", "I verified that the whole transcript must be removed", true),
            ),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) = event.privateAnswer(guildId) {
        if (!StaffGate.isStaff(event.member)) return@privateAnswer DENIED
        val id = event.getOption("id")?.asLong ?: return@privateAnswer INVALID
        if (id <= 0) return@privateAnswer INVALID
        if (event.getOption("reviewed")?.asBoolean != true) return@privateAnswer REVIEW
        when (event.subcommandName) {
            "request" -> erase(event, id)
            "transcript" -> if (removeTranscript(id, event.user.idLong)) {
                "Removed the stored transcript of ticket #$id. Discord messages and copies are separate."
            } else {
                "No settled transcript was available for that ticket."
            }
            else -> INVALID
        }
    }

    private suspend fun erase(event: SlashCommandInteractionEvent, id: Long): String {
        val userId = event.getOption("member")?.asUser?.idLong ?: return INVALID
        if (subjectOf(id) != userId) return INVALID
        if (!StaffGate.isStaff(event.member)) return DENIED
        return when (confirm(id, event.user.idLong, true)) {
            ErasureResult.ERASED -> "Request #$id completed. Past payments cannot be claimed again. " +
                "Enforcement and audit records can remain. Discord messages and downloaded copies are separate."
            ErasureResult.BLOCKED -> "Erasure deferred. Resolve active licenses, sharing or open cases and finish pending transcripts first."
            ErasureResult.INVALID -> INVALID
            ErasureResult.SELF -> "Another staff member must confirm your request."
            ErasureResult.REVIEW_REQUIRED -> REVIEW
        }
    }

    private companion object {
        const val DENIED = "You need Manage Server to confirm erasure."
        const val INVALID = "Check that the number is valid, matches the member and has not expired."
        const val REVIEW = "Complete manual review before confirming permanent removal."
    }
}
