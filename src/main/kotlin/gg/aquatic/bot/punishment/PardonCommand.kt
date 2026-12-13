package gg.aquatic.bot.punishment

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.command.SlashCommand
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData

/** Lifts a punishment before it expires; the roles it withheld return through the reconciler. Always ephemeral and audited. */
class PardonCommand(
    private val store: PunishmentStore,
    private val moderation: MemberModeration,
) : SlashCommand {
    override val data: SlashCommandData = StaffGate.restrict(
        Commands.slash("pardon", "Lifts a punishment").addOptions(
            OptionData(OptionType.INTEGER, "id", "The punishment's number, as /punish answered", true).setMinValue(1),
            OptionData(OptionType.STRING, "reason", "Why, recorded in the audit log", true),
        ),
    )

    override suspend fun execute(event: SlashCommandInteractionEvent) {
        if (!StaffGate.requireStaff(event)) return
        event.deferReply(true).await()
        event.hook.sendMessage(answer(event)).await()
    }

    private suspend fun answer(event: SlashCommandInteractionEvent): String {
        val staff = event.member?.idLong?.let(Actor::Staff) ?: return "This command only works in the server."
        val reason = Reason.parse(event.getOption("reason")?.asString.orEmpty()) ?: return "The reason must be 3 to 500 characters."
        val id = event.getOption("id")?.asLong?.takeIf { it > 0 } ?: return "Give the punishment's number."
        return when (val result = store.pardon(staff, reason, id)) {
            is PunishResult.Pardoned -> {
                val head = "Pardoned ${result.punishment.type.name} #$id of <@${result.punishment.userId}>"
                if (result.punishment.type != PunishmentType.MUTE) return head + "."
                when (val lifted = moderation.clearTimeout(result.punishment.userId, "Staff pardon, punishment #$id")) {
                    ModerationResult.Applied -> "$head; the timeout is lifted."
                    is ModerationResult.Denied -> "$head, but Discord refused to lift the timeout: ${lifted.reason}. Lift it by hand."
                }
            }
            PunishResult.NotFound -> "There is no punishment #$id."
            PunishResult.NotActive -> "Punishment #$id has already ended."
            PunishResult.SelfPardon -> "You cannot pardon your own punishment; ask another staff member."
            else -> "Nothing was changed."
        }
    }
}
