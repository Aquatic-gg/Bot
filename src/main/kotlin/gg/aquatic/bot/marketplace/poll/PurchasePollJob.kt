package gg.aquatic.bot.marketplace.poll

import gg.aquatic.bot.schedule.ScheduledJob
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Runs a [PurchasePoller] on a fixed delay; the scheduler never overlaps two runs of one job. */
class PurchasePollJob(
    private val poller: PurchasePoller,
    override val interval: Duration,
    private val clock: Clock = Clock.systemUTC(),
    override val initialDelay: Duration = 1.minutes,
) : ScheduledJob {
    override val name: String = "marketplace-${poller.marketplace.name.lowercase()}"

    override suspend fun run() {
        poller.runOnce(clock.instant())
    }
}
