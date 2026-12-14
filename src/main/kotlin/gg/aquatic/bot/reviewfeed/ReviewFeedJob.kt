package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Runs the review feed on a fixed delay; the scheduler never overlaps two runs of one job. */
class ReviewFeedJob(
    private val service: ReviewFeedService,
    override val interval: Duration,
    override val initialDelay: Duration = 2.minutes,
) : ScheduledJob {
    override val name: String = "review-feed"

    override suspend fun run() {
        service.pass()
    }
}
