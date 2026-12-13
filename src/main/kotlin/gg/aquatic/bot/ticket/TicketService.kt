package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * What a person can do with tickets, as plain values: who acts, what they ask, the text to answer them. Discord and the
 * database sit behind [discord] and the stores, so the rules run against fakes. The answers are written for the person
 * who clicked and never contain text another user typed.
 */
class TicketService(
    private val store: TicketStore,
    private val audited: AuditedTransactions,
    private val discord: TicketDiscord,
    private val gate: TicketGate,
    private val catalog: ProductCatalog,
    private val transcripts: TranscriptWriter,
    private val supportRoleId: Long,
) {
    private val logger = LoggerFactory.getLogger(TicketService::class.java)

    /** The products a ticket can be opened for, as the modal offers them. */
    suspend fun products(): List<Product> = TicketForm.choices(catalog.adminList())

    /** Posts the message with the open button in the ticket channel. */
    suspend fun panel() {
        discord.postPanel(PANEL_TEXT)
    }

    /** Opens a ticket from the modal values; the answer says what happened, and a refused or failed open leaves no row behind. */
    suspend fun open(userId: Long, raw: RawTicketForm): String {
        when (val decision = gate.check(userId)) {
            is TicketGate.Decision.Denied -> return decision.message
            TicketGate.Decision.Allowed -> Unit
        }
        val products = products()
        val form = when (val parsed = TicketForm.parse(raw, products)) {
            is Validation.Invalid -> return parsed.message
            is Validation.Valid -> parsed.value
        }
        val ticket = when (val opened = store.open(NewTicket(userId, form.productId, form.mcVersion, form.serverSoftware, form.pluginVersion, form.logLink))) {
            is OpenResult.LimitReached -> return "You already have ${opened.maxOpen} open tickets. Close one, or wait for it to be answered, before opening another."
            is OpenResult.Opened -> opened.ticket
        }
        val product = products.first { it.id == ticket.productId }
        val created = try {
            discord.createThread(threadName(ticket, product), userId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not create the thread of ticket {}", ticket.id, failure)
            store.discard(ticket.id)
            return "The ticket could not be opened right now. Please try again in a moment."
        }
        val live = store.attachThread(ticket.id, created.threadId)
        if (live == null) {
            logger.warn("Ticket {} was no longer pending when its thread {} was created", ticket.id, created.threadId)
            return "The ticket could not be opened right now. Please try again in a moment."
        }
        val opening = OpeningMessage(
            ticketId = live.id,
            openerId = userId,
            supportRoleId = supportRoleId,
            productName = product.name,
            priority = live.priority,
            licenseInactive = live.licenseInactive,
            mcVersion = live.mcVersion,
            serverSoftware = live.serverSoftware,
            pluginVersion = live.pluginVersion,
            logLink = live.logLink,
        )
        try {
            discord.postOpening(created.threadId, opening)
            if (!created.openerAdded) {
                discord.post(created.threadId, "Discord would not add the opener to this thread; staff can invite them from here.")
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Could not post the opening message of ticket {} in thread {}", live.id, created.threadId, failure)
            return "Your ticket #${live.id} is open in <#${created.threadId}>, but its details could not be posted. Staff will see it once they look at the thread."
        }
        val joined = if (created.openerAdded) "" else " Discord did not let the bot add you to it, so staff will invite you."
        return "Your ticket #${live.id} is open: <#${created.threadId}>.$joined"
    }

    /** A staff member takes a ticket; a member without the staff right changes nothing and leaves no audit entry. */
    suspend fun claim(userId: Long, isStaff: Boolean, ticketId: Long): String {
        if (!isStaff) return NOT_STAFF
        return when (val change = audited.write(Actor.Staff(userId), CLAIM_REASON) { store.claim(it, ticketId, userId) }) {
            is TicketChange.Changed -> {
                change.ticket.threadId?.let { announce(change.ticket, it, "<@$userId> claimed this ticket.") }
                "You claimed ticket #$ticketId."
            }
            is TicketChange.Unchanged -> if (change.ticket.status != TicketStatus.OPEN) "Ticket #$ticketId is already closed." else "Ticket #$ticketId is already claimed."
            TicketChange.Missing -> MISSING
        }
    }

    /**
     * A staff member closes a ticket. The close is committed with its audit entry first; the transcript follows and, if it
     * fails, stays owed for the lifecycle job. A second close finds the ticket closed and changes nothing.
     */
    suspend fun close(userId: Long, isStaff: Boolean, ticketId: Long): String {
        if (!isStaff) return NOT_STAFF
        return when (val change = audited.write(Actor.Staff(userId), CLOSE_REASON) { store.close(it, ticketId, userId, CloseKind.STAFF) }) {
            is TicketChange.Changed -> {
                finishTranscript(change.ticket)
                "Ticket #$ticketId is closed."
            }
            is TicketChange.Unchanged -> "Ticket #$ticketId is already closed."
            TicketChange.Missing -> MISSING
        }
    }

    /** The opener's rating of a closed ticket, once. */
    suspend fun rate(userId: Long, ticketId: Long, rating: Int): String = when (store.rate(ticketId, userId, rating)) {
        RatingOutcome.Rated -> "Thank you for rating ticket #$ticketId."
        RatingOutcome.AlreadyRated -> "You have already rated ticket #$ticketId."
        RatingOutcome.Refused -> "That rating is not possible."
    }

    /** A message in a ticket thread counts as activity; answers whether the thread belongs to an open ticket. */
    suspend fun onMessage(threadId: Long, authorIsStaff: Boolean): Boolean = store.touch(threadId, authorIsStaff)

    private suspend fun finishTranscript(ticket: Ticket) {
        try {
            transcripts.finish(ticket)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("The transcript of closed ticket {} is not finished yet and stays owed", ticket.id, failure)
        }
    }

    private suspend fun announce(ticket: Ticket, threadId: Long, text: String) {
        try {
            discord.post(threadId, text)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("Could not post in thread {} of ticket {}", threadId, ticket.id, failure)
        }
    }

    private fun threadName(ticket: Ticket, product: Product): String {
        val rank = if (ticket.priority == TicketPriority.BUYER) "P1" else "P2"
        return "[$rank] #${ticket.id} ${product.name}"
    }

    private companion object {
        const val PANEL_TEXT = "Need help? Open a ticket and our team will answer in a private thread."
        const val NOT_STAFF = "Only staff can do that."
        const val MISSING = "That ticket no longer exists."
        val CLAIM_REASON = checkNotNull(Reason.parse("ticket claim via button"))
        val CLOSE_REASON = checkNotNull(Reason.parse("ticket close via button"))
    }
}
