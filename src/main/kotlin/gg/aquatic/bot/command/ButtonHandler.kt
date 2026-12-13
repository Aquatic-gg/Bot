package gg.aquatic.bot.command

import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/**
 * The buttons of one feature. A button's custom id is `<prefix>:<payload>`; the registry hands over what follows the first
 * colon. The payload comes from Discord's client and is untrusted: parse it strictly and check who clicked.
 */
interface ButtonHandler {
    /** Lowercase letters, digits and dashes, starting with a letter; unique among the handlers. */
    val prefix: String

    /** Must acknowledge the interaction within Discord's 3 second window, and answer privately. */
    suspend fun handle(event: ButtonInteractionEvent, payload: String)
}
