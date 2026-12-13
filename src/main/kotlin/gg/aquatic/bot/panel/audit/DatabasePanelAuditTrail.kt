package gg.aquatic.bot.panel.audit

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Writes panel events into the audit log. The write runs in this service's own scope and the caller waits at most
 * [wait] for it: `Database.transaction` cannot be cut short from outside, so a stuck database must not hold a login or
 * logout. An event whose write failed or is still running after [wait] goes to [fallback] (a log line) and a warning.
 * A write that is merely slow can still land afterwards, so such an event may appear in both places.
 */
class DatabasePanelAuditTrail internal constructor(
    private val persist: suspend (PanelAuditEvent) -> Unit,
    private val fallback: PanelAuditTrail,
    private val wait: Duration,
    dispatcher: CoroutineDispatcher,
) : PanelAuditTrail, Service {
    constructor(audited: AuditedTransactions, fallback: PanelAuditTrail, wait: Duration = DEFAULT_WAIT) :
        this({ event -> write(audited, event) }, fallback, wait, Dispatchers.Default)

    override val name = "panel-audit"

    private val logger = LoggerFactory.getLogger(DatabasePanelAuditTrail::class.java)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + dispatcher)

    override suspend fun start() = Unit

    /** Lets running writes finish within the stop limit, then cancels what is left. */
    override suspend fun stop() {
        job.complete()
        if (withTimeoutOrNull(STOP_WAIT) { job.join() } == null) job.cancel()
    }

    override suspend fun record(event: PanelAuditEvent) {
        val write = scope.async { persist(event) }
        try {
            withTimeout(wait) { write.await() }
        } catch (timeout: TimeoutCancellationException) {
            logger.warn("Panel audit write for {} did not finish within {}; logged instead", event.action.key, wait)
            fallback.record(event)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Panel audit write for {} failed; logged instead", event.action.key, failure)
            fallback.record(event)
        }
    }

    private companion object {
        val DEFAULT_WAIT = 2.seconds
        val STOP_WAIT = 1500.milliseconds
        const val SYSTEM_SOURCE = "panel"
        const val NO_TARGET = 0L

        suspend fun write(audited: AuditedTransactions, event: PanelAuditEvent) {
            val actor = event.actorId?.let(Actor::Staff) ?: Actor.System(SYSTEM_SOURCE)
            val reason = checkNotNull(Reason.parse("${event.action.key} ${event.outcome.name.lowercase()}"))
            val after = Snapshot(mapOf("outcome" to event.outcome.name, "path" to event.path, "detail" to event.detail))
            audited.write(actor, reason) { scope ->
                scope.record(
                    AuditAction(event.action.key),
                    AuditTarget(AuditTargetKind.ACCESS, NO_TARGET),
                    after = after,
                    affected = event.subjectId ?: event.actorId,
                )
            }
        }
    }
}
