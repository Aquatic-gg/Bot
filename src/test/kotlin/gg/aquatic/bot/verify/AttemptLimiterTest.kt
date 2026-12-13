package gg.aquatic.bot.verify

import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class AttemptLimiterTest {
    private val clock = MutableClock()
    private val limiter = AttemptLimiter(clock, maxUsers = 3)

    private fun fail(user: Long, times: Int) = repeat(times) { limiter.fail(user) }

    @Test
    fun `five failures lock a member out for the hour minus what has passed, and the lookup is refused`() {
        fail(1L, 5)
        clock.advance(Duration.ofMinutes(10))

        assertEquals(Admission.LockedOut(Duration.ofMinutes(50)), limiter.admit(1L))
        assertEquals(Duration.ofMinutes(50), limiter.lockedOut(1L))
    }

    @Test
    fun `four failures do not lock out`() {
        fail(1L, 4)

        assertEquals(Admission.Admitted, limiter.admit(1L))
        assertNull(limiter.lockedOut(1L))
    }

    @Test
    fun `a failure older than the hour is forgotten`() {
        fail(1L, 4)
        clock.advance(Duration.ofMinutes(61))
        limiter.fail(1L)

        assertEquals(Admission.Admitted, limiter.admit(1L))
    }

    @Test
    fun `a lockout ends when the failures leave the window`() {
        fail(1L, 5)
        clock.advance(Duration.ofMinutes(61))

        assertEquals(Admission.Admitted, limiter.admit(1L))
        assertNull(limiter.lockedOut(1L))
    }

    @Test
    fun `only the fifth failure in the window reports the lockout, so it is audited once`() {
        assertEquals(List(6) { it == 4 }, List(6) { limiter.fail(1L) })
    }

    @Test
    fun `a second lookup within the cooldown or while one runs is refused, and it is free again after both`() {
        assertEquals(Admission.Admitted, limiter.admit(1L))
        assertEquals(Admission.Busy, limiter.admit(1L))

        limiter.release(1L)
        clock.advance(Duration.ofSeconds(5))
        assertEquals(Admission.Cooling(Duration.ofSeconds(10)), limiter.admit(1L))

        clock.advance(Duration.ofSeconds(10))
        assertEquals(Admission.Admitted, limiter.admit(1L))
    }

    @Test
    fun `members are counted apart`() {
        fail(1L, 5)

        assertEquals(Admission.Admitted, limiter.admit(2L))
    }

    @Test
    fun `a full table refuses a new member, and a member it knows still gets through`() {
        listOf(1L, 2L, 3L).forEach { fail(it, 1) }

        assertEquals(Admission.Full, limiter.admit(4L))
        assertEquals(Admission.Admitted, limiter.admit(3L))
        assertFalse(limiter.fail(4L))
    }

    @Test
    fun `idle members are dropped to make room`() {
        listOf(1L, 2L, 3L).forEach { fail(it, 1) }
        clock.advance(Duration.ofMinutes(61))

        assertEquals(Admission.Admitted, limiter.admit(4L))
        assertFalse(limiter.fail(4L))
    }
}
