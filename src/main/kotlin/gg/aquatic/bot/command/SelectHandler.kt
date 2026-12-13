package gg.aquatic.bot.command

import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent

/**
 * The select menus of one feature. A menu's custom id is `<prefix>:<payload>`; the registry hands over what follows the first
 * colon. The payload and the chosen values come from Discord's client and are untrusted: validate them against current state.
 */
interface SelectHandler {
    /** Lowercase letters, digits and dashes, starting with a letter; unique among the handlers. */
    val prefix: String

    /** Must acknowledge the interaction within Discord's 3 second window, and answer privately. */
    suspend fun handle(event: StringSelectInteractionEvent, payload: String)
}
