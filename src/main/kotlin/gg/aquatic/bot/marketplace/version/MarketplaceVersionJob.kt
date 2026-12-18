package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Runs a [MarketplaceVersionService] pass on a fixed delay; the first run is jittered so a restart never lines up with the purchase polls. */
class MarketplaceVersionJob(
    private val service: MarketplaceVersionService,
    override val interval: Duration,
    override val initialDelay: Duration = 3.minutes + Random.nextInt(JITTER_SECONDS).seconds,
) : ScheduledJob {
    override val name: String = "marketplace-versions"

    override suspend fun run() {
        service.pass()
    }

    private companion object {
        const val JITTER_SECONDS = 60
    }
}
