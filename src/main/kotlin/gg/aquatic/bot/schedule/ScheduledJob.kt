package gg.aquatic.bot.schedule

import kotlin.time.Duration

/** A recurring task. [run] is suspend and must not block a thread; a thrown exception only costs that one run. */
interface ScheduledJob {
    val name: String

    /** Wait before the first run. */
    val initialDelay: Duration get() = Duration.ZERO

    /** Wait between the end of one run and the start of the next, so runs never overlap. */
    val interval: Duration

    suspend fun run()
}
