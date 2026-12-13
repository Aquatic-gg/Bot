package gg.aquatic.bot.analysis

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DeadlineCharSequenceTest {
    private fun steppingDeadline(): Deadline {
        var now = 0L
        return Deadline(AnalysisLimits.DEADLINE_MILLIS * 1_000_000L) { now += 1_000_000L; now }
    }

    @Test
    fun `a catastrophic pattern is stopped by the deadline instead of running on`() {
        val hostile = "a".repeat(2000) + "!"
        val text = DeadlineCharSequence(hostile, steppingDeadline())
        assertFailsWith<AnalysisTimeout> { Regex("(a+)+$").containsMatchIn(text) }
    }

    @Test
    fun `a pattern that finishes in time matches normally`() {
        val text = DeadlineCharSequence("java.lang.OutOfMemoryError: Java heap space", steppingDeadline())
        assertTrue(Regex("OutOfMemoryError").containsMatchIn(text))
    }

    @Test
    fun `a part of the text taken for matching is still guarded by the deadline`() {
        var now = 0L
        val expired = Deadline(0L) { now++ }
        val part = DeadlineCharSequence("a".repeat(5000), expired).subSequence(0, 4000)

        assertFailsWith<AnalysisTimeout> { for (index in 0 until part.length) part[index] }
    }
}
