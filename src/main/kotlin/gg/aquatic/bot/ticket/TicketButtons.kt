package gg.aquatic.bot.ticket

import gg.aquatic.bot.command.ButtonHandler
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/** Hands the ticket buttons the registry routes by their prefix to [TicketInteractions], which parses the rest of the id itself. */
class TicketButtons(private val interactions: TicketInteractions) : ButtonHandler {
    override val prefix: String = TicketCustomId.PREFIX

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) = interactions.onButton(event)
}
