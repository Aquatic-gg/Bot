package gg.aquatic.bot.staff.audit

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.schedule.ScheduledJob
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
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Writes staff access events (panel and API) into the audit log. The write runs in this service's own scope and the caller waits at most
 * [wait] for it: `Database.transaction` cannot be cut short from outside, so a stuck database must not hold a login or
 * logout. An event whose write failed or is still running after [wait] goes to [fallback] (a log line) and a warning.
 * A write that is merely slow can still land afterwards, so such an event may appear in both places.
 *
 * Events that carry no staff member and every refused or failed login (also one of a signed-in non-staff Discord user,
 * who has an id but no staff role) are written at most [ANONYMOUS_LIMIT] a minute together, because anybody can cause
 * them and each row is permanent; the rest are counted and the count is logged by the periodic [run]. Events of a staff
 * member, such as sessions and revocations, are not capped. Refused API calls (write and read) have their own limit in
 * the rejection audit and are not counted twice.
 */
class DatabaseStaffAuditTrail internal constructor(
    private val persist: suspend (StaffAuditEvent) -> Unit,
    private val fallback: StaffAuditTrail,
    private val wait: Duration,
    dispatcher: CoroutineDispatcher,
    clock: Clock = Clock.systemUTC(),
) : StaffAuditTrail, Service, ScheduledJob {
    constructor(audited: AuditedTransactions, fallback: StaffAuditTrail, wait: Duration = DEFAULT_WAIT) :
        this({ event -> write(audited, event) }, fallback, wait, Dispatchers.Default)

    override val name = "panel-audit"
    override val interval: Duration = 30.seconds

    private val logger = LoggerFactory.getLogger(DatabaseStaffAuditTrail::class.java)
    private val anonymous = AuditBurstLimit(clock, ANONYMOUS_LIMIT, "staff access events anybody can cause", logger)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + dispatcher)

    override suspend fun start() = Unit

    /** Lets running writes finish within the stop limit, then cancels what is left. */
    override suspend fun stop() {
        job.complete()
        if (withTimeoutOrNull(STOP_WAIT) { job.join() } == null) job.cancel()
    }

    override suspend fun run() = anonymous.closeWindowIfOver()

    override suspend fun record(event: StaffAuditEvent) {
        if (isCapped(event) && !anonymous.admit()) return
        val write = scope.async { persist(event) }
        try {
            withTimeout(wait) { write.await() }
        } catch (timeout: TimeoutCancellationException) {
            logger.warn("Staff audit write for {} did not finish within {}; logged instead", event.action.key, wait)
            fallback.record(event)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Staff audit write for {} failed; logged instead", event.action.key, failure)
            fallback.record(event)
        }
    }

    companion object {
        const val ANONYMOUS_LIMIT = 20
        private val DEFAULT_WAIT = 2.seconds
        private val STOP_WAIT = 1500.milliseconds
        private const val NO_TARGET = 0L

        private fun isCapped(event: StaffAuditEvent): Boolean = when (event.action) {
            StaffAuditAction.LOGIN_DENIED -> true
            StaffAuditAction.API_WRITE_REJECTED, StaffAuditAction.API_READ_REJECTED -> false
            else -> event.actorId == null
        }

        private suspend fun write(audited: AuditedTransactions, event: StaffAuditEvent) {
            val actor = event.actorId?.let(Actor::Staff) ?: Actor.System(event.action.key.substringBefore('.'))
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
