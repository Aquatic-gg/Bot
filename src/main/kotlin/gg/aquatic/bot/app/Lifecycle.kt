package gg.aquatic.bot.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory

/**
 * Starts services in order and stops them in reverse. Every stop is bounded by the service's
 * [Service.stopTimeout] and a failing or hanging stop never prevents the remaining ones.
 */
class Lifecycle(private val services: List<Service>) {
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
        while (started.isNotEmpty()) {
            stopOne(started.removeLast())
        }
    }

    private suspend fun stopOne(service: Service) {
        logger.info("Stopping {}", service.name)
        try {
            withTimeout(service.stopTimeout) { service.stop() }
        } catch (timeout: TimeoutCancellationException) {
            logger.warn("{} did not stop within {}, moving on", service.name, service.stopTimeout, timeout)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Stopping {} failed, continuing with the rest", service.name, failure)
        }
    }
}
