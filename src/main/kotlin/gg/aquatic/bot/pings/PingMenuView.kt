package gg.aquatic.bot.pings

import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.selections.SelectOption
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData

/** Builds the private message that carries the ping menu, and the words for what a submission did. Nothing it sends mentions anyone. */
object PingMenuView {
    const val SELECT_ID = "pings:pick"

    fun create(state: PingMenuState, note: String? = null): MessageCreateData {
        val builder = MessageCreateBuilder().setAllowedMentions(emptySet())
        val intro = when (state) {
            is PingMenuState.Open -> "Tick the products whose releases should ping you. Untick to stop."
            PingMenuState.NoPings -> "No product has release pings yet."
            PingMenuState.NotMember -> "You need to be a member of the server to choose release pings."
            PingMenuState.Unavailable -> "Discord could not be reached just now. Please try again in a moment."
        }
        builder.setContent(listOfNotNull(note, intro).joinToString("\n\n"))
        if (state is PingMenuState.Open) builder.setComponents(ActionRow.of(menu(state)))
        return builder.build()
    }

    /** Replaces the whole message, so an unusable menu disappears. */
    fun edit(state: PingMenuState, note: String? = null): MessageEditData = MessageEditData.fromCreateData(create(state, note))

    fun describe(outcome: PingOutcome): String = when (outcome) {
        is PingOutcome.Changed -> changed(outcome)
        is PingOutcome.Unchanged -> if (outcome.ignored) "Nothing changed. Some choices are not available any more." else "Nothing changed."
        is PingOutcome.Cooldown -> "You changed your pings a moment ago. Try again in ${outcome.seconds} s."
        PingOutcome.NoPings -> "No product has release pings any more."
        PingOutcome.NotMember -> "You need to be a member of the server to choose release pings."
        PingOutcome.Unavailable -> "Discord could not be reached just now, nothing was changed. Please try again in a moment."
    }

    private fun changed(outcome: PingOutcome.Changed): String {
        val parts = listOfNotNull(
            outcome.added.takeIf { it.isNotEmpty() }?.let { "You will be pinged for ${names(it)}." },
            outcome.removed.takeIf { it.isNotEmpty() }?.let { "You will no longer be pinged for ${names(it)}." },
            outcome.failed.takeIf { it.isNotEmpty() }?.let { "Could not change ${names(it)}, try again later." },
            outcome.withheld.takeIf { it.isNotEmpty() }?.let { "Not added: ${names(it)} has a role with permissions a ping role must not have. Please tell the staff." },
            "Some choices are not available any more.".takeIf { outcome.ignored },
        )
        return parts.joinToString(" ")
    }

    private fun names(names: List<String>) = names.joinToString(", ") { MarkdownSanitizer.escape(it) }

    private fun menu(state: PingMenuState.Open): StringSelectMenu =
        StringSelectMenu.create(SELECT_ID)
            .setPlaceholder("Release pings")
            .setRequiredRange(0, state.choices.size)
            .addOptions(state.choices.map { SelectOption.of(it.name.take(MAX_OPTION_TEXT), it.value).withDefault(it.roleId in state.held) })
            .build()

    private const val MAX_OPTION_TEXT = 100
}
