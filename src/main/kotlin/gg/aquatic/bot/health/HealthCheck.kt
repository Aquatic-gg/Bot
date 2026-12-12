package gg.aquatic.bot.health

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Runs the named probes in parallel, each under [timeout], so one slow dependency cannot stall the answer. */
class HealthCheck(
    private val probes: Map<String, HealthProbe>,
    private val timeout: Duration = 1500.milliseconds,
) {
    private val logger = LoggerFactory.getLogger(HealthCheck::class.java)

    suspend fun report(): HealthReport = coroutineScope {
        val results = probes.map { (name, probe) -> async { name to passes(name, probe) } }.awaitAll()
        HealthReport(results.filterNot { it.second }.map { it.first })
    }

    private suspend fun passes(name: String, probe: HealthProbe): Boolean = try {
        withTimeoutOrNull(timeout) { probe.check() } ?: false.also { logger.warn("Health probe {} timed out or failed", name) }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        logger.warn("Health probe {} threw", name, failure)
        false
    }
}
