package gg.aquatic.bot.health

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Runs the named probes in parallel, each under [timeout], so one slow dependency cannot stall the answer.
 * A probe runs detached on [probeDispatcher]: the caller is released at the deadline even when the probe blocks its thread,
 * and the probe is cancelled (a blocking probe is interrupted only if it is written to be).
 */
class HealthCheck(
    private val probes: Map<String, HealthProbe>,
    private val timeout: Duration = 1500.milliseconds,
    probeDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val logger = LoggerFactory.getLogger(HealthCheck::class.java)
    private val probeScope = CoroutineScope(SupervisorJob() + probeDispatcher)

    suspend fun report(): HealthReport = coroutineScope {
        val results = probes.map { (name, probe) -> async { name to passes(name, probe) } }.awaitAll()
        HealthReport(results.filterNot { it.second }.map { it.first })
    }

    private suspend fun passes(name: String, probe: HealthProbe): Boolean {
        val attempt = probeScope.async { run(name, probe) }
        try {
            return withTimeoutOrNull(timeout) { attempt.await() }
                ?: false.also { logger.warn("Health probe {} timed out", name) }
        } finally {
            attempt.cancel()
        }
    }

    private suspend fun run(name: String, probe: HealthProbe): Boolean = try {
        probe.check()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        logger.warn("Health probe {} threw", name, failure)
        false
    }
}
