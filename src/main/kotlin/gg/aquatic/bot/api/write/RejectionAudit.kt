package gg.aquatic.bot.api.write

import gg.aquatic.bot.panel.audit.PanelAuditAction
import gg.aquatic.bot.panel.audit.PanelAuditEvent
import gg.aquatic.bot.panel.audit.PanelAuditOutcome
import gg.aquatic.bot.panel.audit.PanelAuditTrail
import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Audits write calls that were refused before they changed anything. Unsigned calls cost the sender nothing, so at most
 * [LIMIT] entries are written a minute; the rest are counted and the count is logged. A failing audit never changes
 * the answer the caller gets.
 */
class RejectionAudit(private val trail: PanelAuditTrail, private val clock: Clock) : ScheduledJob {
    override val name = "write-rejection-audit"
    override val interval: Duration = 30.seconds

    private val logger = LoggerFactory.getLogger(RejectionAudit::class.java)
    private var windowStart = Long.MIN_VALUE / 2
    private var written = 0
    private var dropped = 0

    /** A call whose signature, timestamp or key did not check out; the sender is unknown, so the entry has no staff actor. */
    suspend fun rejected(path: String, code: String) = record(PanelAuditAction.API_WRITE_REJECTED, null, path, code)

    /** A correctly signed call for a staff member who may not manage products. */
    suspend fun denied(path: String, actorId: Long, code: String) = record(PanelAuditAction.API_WRITE_DENIED, actorId, path, code)

    private suspend fun record(action: PanelAuditAction, actorId: Long?, path: String, code: String) {
        if (!admit()) return
        try {
            trail.record(PanelAuditEvent.of(clock.instant(), actorId, emptySet(), action, PanelAuditOutcome.DENIED, path, code))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("The audit entry of a refused write call ({}) could not be recorded", action.key, e)
        }
    }

    /** Logs the count of a window that has closed even when no further refusal arrives to close it. */
    override suspend fun run() = closeWindowIfOver(clock.millis())

    @Synchronized
    private fun closeWindowIfOver(now: Long) {
        if (now - windowStart < WINDOW_MILLIS) return
        if (dropped > 0) logger.warn("{} refused write calls were not audited in the last minute", dropped)
        windowStart = now
        written = 0
        dropped = 0
    }

    @Synchronized
    private fun admit(): Boolean {
        closeWindowIfOver(clock.millis())
        if (written < LIMIT) {
            written++
            return true
        }
        if (dropped++ == 0) logger.warn("More than {} refused write calls in a minute; the rest are only counted", LIMIT)
        return false
    }

    companion object {
        const val LIMIT = 20
        private const val WINDOW_MILLIS = 60_000L
    }
}
