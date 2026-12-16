package gg.aquatic.bot.ticket

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.analysis.AnalysisRunner
import gg.aquatic.bot.analysis.source.SourceExtractor
import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.command.awaitWithin
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Product
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
    private val operations: MemberOperations,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val analysis: AnalysisRunner? = null,
) {
    private val logger = LoggerFactory.getLogger(TicketInteractions::class.java)
    private val recentMessages = LinkedHashSet<Long>()

    suspend fun onButton(event: ButtonInteractionEvent) {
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
        val operation = operations.enter(event.user.idLong)
        if (operation == null) {
            event.reply("Data erasure is in progress. Please try again later.").setEphemeral(true).await()
            return
        }
        operation.use { submit(event) }
    }

    private suspend fun submit(event: ModalInteractionEvent) {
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
        if (thread.parentChannel.idLong != channelId || !firstDelivery(event.message.idLong)) return
        if (!service.onMessage(thread.idLong, isStaff(event.member))) return
        val attachments = event.message.attachments.map { TextSource.Attachment(it.fileName, it.size.toLong(), it.url) }
        analysis?.submit(thread.idLong, SourceExtractor.from(event.message.contentRaw, attachments))
    }

    @Synchronized
    private fun firstDelivery(messageId: Long): Boolean {
        if (!recentMessages.add(messageId)) return false
        if (recentMessages.size > 1_024) recentMessages.removeFirst()
        return true
    }

    private suspend fun loadProducts(): List<Product>? =
        awaitWithin(dispatcher, MODAL_LOOKUP, logger, "The products for the ticket form could not be read") { service.products() }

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
            logger.error("Rating ticket {} failed ({})", action.ticketId, failure.javaClass.simpleName)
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
            logger.error("A ticket interaction failed ({})", failure.javaClass.simpleName)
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
