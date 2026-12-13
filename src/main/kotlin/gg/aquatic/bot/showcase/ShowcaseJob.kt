package gg.aquatic.bot.showcase

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** The daily pass: refreshed numbers reach the messages, and a message deleted by hand comes back. */
class ShowcaseJob(private val service: ShowcaseService) : ScheduledJob {
    override val name = "showcase"
    override val initialDelay: Duration = 1.minutes
    override val interval: Duration = 1.days

    override suspend fun run() = service.pass()
}
