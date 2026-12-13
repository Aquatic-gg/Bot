package gg.aquatic.bot.analysis

/** A point in time after which work must stop; [nanoTime] is injectable so tests control the clock. */
class Deadline(private val timeoutNanos: Long, private val nanoTime: () -> Long = System::nanoTime) {
    private val start = nanoTime()

    fun expired(): Boolean = nanoTime() - start > timeoutNanos

    /** Throws [AnalysisTimeout] when the deadline has passed. */
    fun check() {
        if (expired()) throw AnalysisTimeout()
    }

    companion object {
        fun ofMillis(millis: Long = AnalysisLimits.DEADLINE_MILLIS): Deadline = Deadline(millis * 1_000_000L)
    }
}
