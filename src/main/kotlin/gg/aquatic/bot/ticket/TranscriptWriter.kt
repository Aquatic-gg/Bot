package gg.aquatic.bot.ticket

import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Finishes what a close owes: the transcript is stored, the thread locked and archived, and the opener sent the file.
 * Every step can run again, so the ticket stays PENDING until the delivery has an answer and the lifecycle job
 * picks it up after a crash.
 */
class TranscriptWriter(
    private val transcripts: TranscriptStore,
    private val discord: TicketDiscord,
) {
    private val logger = LoggerFactory.getLogger(TranscriptWriter::class.java)
    private val running = ConcurrentHashMap.newKeySet<Long>()

    /** Does nothing for a ticket whose transcript is not PENDING or is being finished by another caller. */
    suspend fun finish(ticket: Ticket) {
        if (!running.add(ticket.id)) return
        try {
            if (transcripts.state(ticket.id) == TranscriptState.PENDING) deliver(ticket)
        } finally {
            running.remove(ticket.id)
        }
    }

    private suspend fun deliver(ticket: Ticket) {
        val thread = ticket.threadId
        val text = transcripts.body(ticket.id) ?: store(ticket, thread)
        if (thread != null) archive(ticket, thread)
        val opener = ticket.openerDiscordId
        if (opener == null) {
            transcripts.settle(ticket.id, TranscriptState.STORED)
            return
        }
        val file = text.toByteArray(Charsets.UTF_8)
        val message = DmMessage(
            text = "Your support ticket #${ticket.id} was closed. The conversation is attached. How did we do?",
            fileName = "ticket-${ticket.id}.txt",
            fileBytes = file,
            ratingTicketId = ticket.id,
        )
        val state = if (discord.dm(opener, message) == DmResult.Delivered) TranscriptState.DELIVERED else TranscriptState.UNDELIVERABLE
        transcripts.settle(ticket.id, state)
    }

    private suspend fun store(ticket: Ticket, thread: Long?): String {
        val history = if (thread != null && discord.exists(thread)) discord.history(thread) else ThreadHistory(emptyList(), truncated = false)
        val rendered = TranscriptRender.render(history)
        transcripts.save(ticket, rendered.text, rendered.truncated)
        return rendered.text
    }

    private suspend fun archive(ticket: Ticket, thread: Long) {
        try {
            discord.lockAndArchive(thread)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("Could not lock and archive thread {} of ticket {}", thread, ticket.id, failure)
        }
    }
}
