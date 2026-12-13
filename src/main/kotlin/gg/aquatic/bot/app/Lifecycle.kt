package gg.aquatic.bot.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Starts services in order and stops them in reverse. Every stop is bounded by the service's
 * [Service.stopTimeout] and a failing or hanging stop never prevents the remaining ones. All stops together share
 * [stopBudget], which must fit inside the grace the platform gives (Docker: 10 s): a service that would run past it is
 * cut off at the budget, and one that comes after the budget is spent is skipped with a warning.
 */
class Lifecycle(
    private val services: List<Service>,
    private val stopBudget: Duration = STOP_BUDGET,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val logger = LoggerFactory.getLogger(Lifecycle::class.java)
    private val lock = Mutex()
    private val started = ArrayDeque<Service>()

    /** On any failure, including cancellation, the services already started are stopped before it is rethrown. */
    suspend fun start() {
        lock.withLock {
            try {
                for (service in services) {
                    logger.info("Starting {}", service.name)
                    service.start()
                    started.addLast(service)
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable) { stopStarted() }
                throw failure
            }
        }
    }

    /** Idempotent: a second call finds nothing left to stop. Waits for a start in progress to unwind first. */
    suspend fun stop() {
        lock.withLock { stopStarted() }
    }

    private suspend fun stopStarted() {
        val begun = timeSource.markNow()
        while (started.isNotEmpty()) {
            stopOne(started.removeLast(), stopBudget - begun.elapsedNow())
        }
    }

    private suspend fun stopOne(service: Service, left: Duration) {
        val limit = minOf(service.stopTimeout, left).coerceAtLeast(Duration.ZERO)
        logger.info("Stopping {}", service.name)
        try {
            withTimeout(limit) { service.stop() }
        } catch (timeout: TimeoutCancellationException) {
            logger.warn("{} did not stop within {}, moving on", service.name, limit, timeout)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Stopping {} failed, continuing with the rest", service.name, failure)
        }
    }

    companion object {
        /** One second under Docker's default 10 s stop grace, for the exit after the last service. */
        val STOP_BUDGET = 9.seconds
    }
}
