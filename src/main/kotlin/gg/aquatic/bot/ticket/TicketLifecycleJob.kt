package gg.aquatic.bot.ticket

import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration as KotlinDuration

/**
 * Keeps tickets moving without anyone clicking: warns an idle ticket, closes it once the warning went unanswered,
 * finishes the transcript a close left owed, and drops tickets that never got a thread. One ticket failing is logged and
 * never stops the others. A ticket's license state is never read here: a marked ticket is closed like any other.
 */
class TicketLifecycleJob(
    private val store: TicketStore,
    private val service: TicketService,
    private val warnHours: Int,
    private val closeHours: Int,
) : ScheduledJob {
    override val name: String = "ticket-lifecycle"
    override val initialDelay: KotlinDuration = 1.minutes
    override val interval: KotlinDuration = 10.minutes

    private val logger = LoggerFactory.getLogger(TicketLifecycleJob::class.java)

    override suspend fun run() {
        each("close", store.dueForClose(closeHours)) { service.closeIdle(it, closeHours) }
        each("warn", store.dueForWarning(warnHours)) { service.warnIdle(it, closeHours) }
        each("transcript", store.pendingTranscripts(TRANSCRIPT_GRACE)) { service.finishOwedTranscript(it) }
        val dropped = store.discardStalePending(PENDING_AGE)
        if (dropped > 0) logger.warn("Dropped {} tickets that never got a thread", dropped)
    }

    private suspend fun each(what: String, tickets: List<Ticket>, action: suspend (Ticket) -> Unit) {
        for (ticket in tickets) {
            try {
                action(ticket)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("Could not {} ticket {} ({})", what, ticket.id, failure.javaClass.simpleName)
            }
        }
    }

    internal companion object {
        /** A close that just committed is still delivering its own transcript; the job only takes over after this. */
        val TRANSCRIPT_GRACE: Duration = Duration.ofMinutes(2)
        val PENDING_AGE: Duration = Duration.ofMinutes(10)
    }
}
