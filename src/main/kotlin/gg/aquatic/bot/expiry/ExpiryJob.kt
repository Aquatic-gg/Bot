package gg.aquatic.bot.expiry

import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Runs every [ExpirySweep] in order, each in its own try/catch, so one failing sweep never keeps the others from running. */
class ExpiryJob(
    private val sweeps: List<ExpirySweep>,
    override val interval: Duration = 30.seconds,
) : ScheduledJob {
    override val name: String = "access-expiry"
    override val initialDelay: Duration = 30.seconds

    private val logger = LoggerFactory.getLogger(ExpiryJob::class.java)

    override suspend fun run() {
        sweeps.forEach { sweep ->
            try {
                sweep.run()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("Expiry sweep {} failed, it runs again in {}", sweep.name, interval, failure)
            }
        }
    }
}
