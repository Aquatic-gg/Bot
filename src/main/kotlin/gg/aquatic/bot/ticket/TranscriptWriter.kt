package gg.aquatic.bot.ticket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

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

    /** Does nothing for a ticket whose transcript is not PENDING or is being finished by another caller. */
    suspend fun finish(ticket: Ticket) {
        transcripts.reserve(ticket.id)?.use {
            if (transcripts.state(ticket.id) == TranscriptState.PENDING) deliver(ticket)
        }
    }

    private suspend fun deliver(ticket: Ticket) {
        val thread = ticket.threadId
        val text = transcripts.body(ticket.id) ?: store(ticket, thread) ?: return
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
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            val state = if (discord.dm(opener, message) == DmResult.Delivered) TranscriptState.DELIVERED else TranscriptState.UNDELIVERABLE
            transcripts.settle(ticket.id, state)
        }
    }

    private suspend fun store(ticket: Ticket, thread: Long?): String? {
        val history = if (thread != null && discord.exists(thread)) discord.history(thread) else ThreadHistory(emptyList(), truncated = false)
        return transcripts.save(ticket, history)
    }

    private suspend fun archive(ticket: Ticket, thread: Long) {
        try {
            discord.lockAndArchive(thread)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("Could not lock and archive the thread of ticket {} ({})", ticket.id, failure.javaClass.simpleName)
        }
    }
}
