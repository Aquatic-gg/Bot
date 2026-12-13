package gg.aquatic.bot.ticket

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.product.Product
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.components.Component
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * Turns the ticket events of JDA into calls on [TicketService]. Every interaction is acknowledged before the database or
 * Discord is asked for anything that can take long, because Discord drops an interaction left unanswered for three
 * seconds; the modal button is the one exception, whose answer is the modal and whose product lookup is bounded.
 */
class TicketInteractions(
    private val service: TicketService,
    private val guildId: Long,
    private val channelId: Long,
    private val supportRoleId: Long,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val logger = LoggerFactory.getLogger(TicketInteractions::class.java)

    suspend fun onButton(event: ButtonInteractionEvent) {
        if (!TicketCustomId.isTicket(event.componentId)) return
        val inGuild = event.guild?.idLong == guildId
        when (val action = TicketCustomId.parse(event.componentId)) {
            TicketCustomId.Action.Open -> if (inGuild) openModal(event) else invalid(event)
            is TicketCustomId.Action.Claim -> if (inGuild) respond(event) { service.claim(event.user.idLong, isStaff(event.member), action.ticketId) } else invalid(event)
            is TicketCustomId.Action.Close -> if (inGuild) respond(event) { service.close(event.user.idLong, isStaff(event.member), action.ticketId) } else invalid(event)
            is TicketCustomId.Action.Rate -> rate(event, action)
            null -> invalid(event)
        }
    }

    suspend fun onModal(event: ModalInteractionEvent) {
        if (!TicketCustomId.isTicket(event.modalId)) return
        if (event.guild?.idLong != guildId || TicketCustomId.parse(event.modalId) != TicketCustomId.Action.Open) {
            invalid(event)
            return
        }
        val raw = RawTicketForm(
            product = event.text(TicketForm.FIELD_PRODUCT),
            mcVersion = event.text(TicketForm.FIELD_MC_VERSION),
            serverSoftware = event.text(TicketForm.FIELD_SOFTWARE),
            pluginVersion = event.text(TicketForm.FIELD_PLUGIN_VERSION),
            logLink = event.text(TicketForm.FIELD_LOG_LINK),
        )
        respond(event) { service.open(event.user.idLong, raw) }
    }

    /** Counts a message in a ticket thread as activity. Everything that is not such a message is dropped before the database is asked. */
    suspend fun onMessage(event: MessageReceivedEvent) {
        if (!event.isFromGuild || event.author.isBot || event.isWebhookMessage) return
        if (event.guild.idLong != guildId || event.channelType != ChannelType.GUILD_PRIVATE_THREAD) return
        val thread = event.channel.asThreadChannel()
        if (thread.parentChannel.idLong != channelId) return
        service.onMessage(thread.idLong, isStaff(event.member))
    }

    /** The lookup runs on its own coroutine: a blocked database call cannot be interrupted, so only the wait for it can end at the deadline. */
    private suspend fun loadProducts(): List<Product>? {
        val lookup = CoroutineScope(dispatcher).async { service.products() }
        return try {
            withTimeoutOrNull(MODAL_LOOKUP) { lookup.await() }.also { if (it == null) lookup.cancel() }
        } catch (cancellation: CancellationException) {
            lookup.cancel()
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("The products for the ticket form could not be read", failure)
            null
        }
    }

    private suspend fun openModal(event: ButtonInteractionEvent) {
        val products = loadProducts()
        val modal = products?.let { TicketModal.build(TicketCustomId.open(), it) }
        if (modal == null) {
            val text = if (products == null) "Tickets are slow to answer right now. Please try again." else "No product can be reported at the moment."
            event.reply(text).setEphemeral(true).await()
            return
        }
        event.replyModal(modal).await()
    }

    private suspend fun rate(event: ButtonInteractionEvent, action: TicketCustomId.Action.Rate) {
        event.deferEdit().await()
        val text = try {
            service.rate(event.user.idLong, action.ticketId, action.rating)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Rating ticket {} failed", action.ticketId, failure)
            event.hook.sendMessage(FAILED).setEphemeral(true).await()
            return
        }
        event.hook.editOriginal(text).setComponents(emptyList()).await()
    }

    private suspend fun respond(event: IReplyCallback, work: suspend () -> String) {
        event.deferReply(true).await()
        val text = try {
            work()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("A ticket interaction failed", failure)
            FAILED
        }
        event.hook.editOriginal(text).setAllowedMentions(emptyList()).await()
    }

    private suspend fun invalid(event: IReplyCallback) {
        event.reply(INVALID).setEphemeral(true).await()
    }

    private fun isStaff(member: Member?): Boolean =
        StaffGate.isStaff(member) || member?.roles?.any { it.idLong == supportRoleId } == true

    private fun ModalInteractionEvent.text(id: String): String? {
        val mapping = getValue(id) ?: return null
        return if (mapping.type == Component.Type.STRING_SELECT) mapping.asStringList.firstOrNull() else mapping.asOptionalString
    }

    private companion object {
        val MODAL_LOOKUP = 2.seconds
        const val INVALID = "That button is no longer valid."
        const val FAILED = "Something went wrong. Please try again."
    }
}
