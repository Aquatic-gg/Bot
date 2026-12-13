package gg.aquatic.bot.analysis

/**
 * A view of [delegate] for a regex to match against: every [CHECK_INTERVAL] reads it checks [deadline], so a
 * pattern that backtracks without end is stopped by [AnalysisTimeout] instead of holding a thread.
 */
class DeadlineCharSequence(private val delegate: CharSequence, private val deadline: Deadline) : CharSequence {
    private var reads = 0

    override val length: Int get() = delegate.length

    override fun get(index: Int): Char {
        if (++reads % CHECK_INTERVAL == 0) deadline.check()
        return delegate[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        DeadlineCharSequence(delegate.subSequence(startIndex, endIndex), deadline)

    override fun toString(): String = delegate.toString()

    private companion object {
        const val CHECK_INTERVAL = 1024
    }
}
