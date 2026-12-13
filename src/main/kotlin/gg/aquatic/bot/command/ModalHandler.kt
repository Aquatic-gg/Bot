package gg.aquatic.bot.command

import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent

/**
 * The modals of one feature. A modal's custom id is `<prefix>:<payload>`; the registry hands over what follows the first
 * colon. The payload and every field come from Discord's client and are untrusted: parse strictly and check who submitted.
 */
interface ModalHandler {
    /** Lowercase letters, digits and dashes, starting with a letter; unique among the handlers. */
    val prefix: String

    /** Must acknowledge the interaction within Discord's 3 second window, and answer privately. */
    suspend fun handle(event: ModalInteractionEvent, payload: String)
}
