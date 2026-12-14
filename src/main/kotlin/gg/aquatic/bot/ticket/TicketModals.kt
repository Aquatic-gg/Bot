package gg.aquatic.bot.ticket

import gg.aquatic.bot.command.ModalHandler
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent

/** Hands the ticket modals the registry routes by their prefix to [TicketInteractions], which parses the rest of the id itself. */
class TicketModals(private val interactions: TicketInteractions) : ModalHandler {
    override val prefix: String = TicketCustomId.PREFIX

    override suspend fun handle(event: ModalInteractionEvent, payload: String) = interactions.onModal(event)
}
