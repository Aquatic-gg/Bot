package gg.aquatic.bot.stats

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Wakes the refresher regularly; the refresher's own per-source interval decides what is actually asked. */
class StatsRefreshJob(private val refresher: StatsRefresher) : ScheduledJob {
    override val name = "stats-refresh"
    override val initialDelay: Duration = 2.minutes
    override val interval: Duration = 10.minutes

    override suspend fun run() = refresher.refreshDue()
}
