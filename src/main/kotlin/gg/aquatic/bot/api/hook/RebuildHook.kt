package gg.aquatic.bot.api.hook

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.config.RebuildHookConfig
import gg.aquatic.bot.product.ProductChangeListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Tells the website that the registry changed. Signals are conflated: after the first one the hook waits [quiet] so a
 * burst of writes ends in one POST, and a signal that arrives during a send is kept for exactly one more. A pending
 * signal is dropped at stop. Logs carry the host and a status or exception class, never the URL, secret or signature.
 */
class RebuildHook(
    private val config: RebuildHookConfig,
    private val transport: HookTransport,
    private val clock: Clock,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val quiet: Duration = QUIET,
    private val backoff: List<Duration> = BACKOFF,
) : Service, ProductChangeListener {
    override val name = "rebuild-hook"
    override val stopTimeout: Duration = STOP_GRACE + 1.seconds

    private val logger = LoggerFactory.getLogger(RebuildHook::class.java)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var worker: Job? = null

    override fun changed() {
        signals.trySend(Unit)
    }

    override suspend fun start() {
        worker = scope.launch {
            for (signal in signals) {
                delay(quiet)
                signals.tryReceive()
                deliver()
            }
        }
    }

    /**
     * Cancels the waiting and the retries at once. A POST already on the wire is shielded from that and gets
     * [STOP_GRACE] to be answered; stop then closes the transport and returns, so it never takes longer than
     * [stopTimeout]. A protected POST that is still unanswered may keep running, up to [TIMEOUT], until the process exits.
     */
    override suspend fun stop() {
        signals.close()
        scope.coroutineContext[Job]?.cancel()
        withTimeoutOrNull(STOP_GRACE) { worker?.join() }
        transport.close()
    }

    private suspend fun deliver() {
        for (attempt in 1..backoff.size + 1) {
            val outcome = try {
                attemptOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome.Failed(e.javaClass.simpleName)
            }
            when (outcome) {
                is Outcome.Delivered -> {
                    logger.info("Rebuild hook delivered to {} with status {}", config.host, outcome.status)
                    return
                }
                is Outcome.Refused -> {
                    logger.warn("Rebuild hook refused by {} with status {}, not retried", config.host, outcome.status)
                    return
                }
                is Outcome.Failed -> {
                    if (attempt > backoff.size) {
                        logger.warn("Rebuild hook to {} failed {} times, last: {}", config.host, attempt, outcome.reason)
                        return
                    }
                    logger.warn("Rebuild hook to {} failed (attempt {}): {}", config.host, attempt, outcome.reason)
                    delay(backoff[attempt - 1])
                }
            }
        }
    }

    private suspend fun attemptOnce(): Outcome {
        val timestamp = clock.instant().epochSecond
        val headers = mapOf(
            HookSignature.TIMESTAMP_HEADER to timestamp.toString(),
            HookSignature.SIGNATURE_HEADER to HookSignature.sign(config.secret, timestamp, BODY),
        )
        val status = withContext(NonCancellable) { withTimeoutOrNull(TIMEOUT) { transport.post(config.url, headers, BODY) } }
            ?: return Outcome.Failed("timeout")
        return when {
            status in 200..299 -> Outcome.Delivered(status)
            status == 429 || status >= 500 -> Outcome.Failed("status $status")
            else -> Outcome.Refused(status)
        }
    }

    private sealed interface Outcome {
        data class Delivered(val status: Int) : Outcome
        data class Refused(val status: Int) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    companion object {
        const val BODY = """{"event":"registry.changed"}"""
        val QUIET = 2.seconds
        val TIMEOUT = 5.seconds
        val STOP_GRACE = 1.seconds
        val BACKOFF = listOf(1.seconds, 5.seconds)
    }
}
