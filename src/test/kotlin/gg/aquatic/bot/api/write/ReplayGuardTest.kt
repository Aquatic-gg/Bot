package gg.aquatic.bot.api.write

import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class ReplayGuardTest {
    private val clock = MutableClock()

    @Test
    fun `a signature seen within 120 seconds is a replay, and usable again after`() {
        val guard = ReplayGuard(clock)

        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("a"))
        clock.advance(Duration.ofSeconds(119))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("a"))
        clock.advance(Duration.ofSeconds(1))
        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("a"))
    }

    @Test
    fun `a full guard admits nothing new and does not forget a live signature`() {
        val guard = ReplayGuard(clock, capacity = 3)
        listOf("a", "b", "c").forEach { assertEquals(ReplayGuard.Outcome.FRESH, guard.admit(it)) }

        assertEquals(ReplayGuard.Outcome.FULL, guard.admit("d"))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("a"))
    }

    @Test
    fun `expired entries make room again`() {
        val guard = ReplayGuard(clock, capacity = 2)
        guard.admit("a")
        clock.advance(Duration.ofSeconds(60))
        guard.admit("b")
        assertEquals(ReplayGuard.Outcome.FULL, guard.admit("c"))

        clock.advance(Duration.ofSeconds(61))

        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("c"))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("b"))
    }
}
