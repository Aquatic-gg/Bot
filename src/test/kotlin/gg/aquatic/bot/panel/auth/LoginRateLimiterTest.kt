package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginRateLimiterTest {
    private val clock = MutableClock()

    @Test
    fun `the 11th request of one key in the window is denied`() {
        val limiter = LoginRateLimiter(clock)

        val results = (1..11).map { limiter.allow("1.2.3.4") }

        assertEquals(List(10) { true } + false, results)
    }

    @Test
    fun `the key is allowed again after the window`() {
        val limiter = LoginRateLimiter(clock)
        repeat(11) { limiter.allow("1.2.3.4") }

        clock.advance(Duration.ofSeconds(61))

        assertTrue(limiter.allow("1.2.3.4"))
    }

    @Test
    fun `one key at its limit does not block another`() {
        val limiter = LoginRateLimiter(clock)
        repeat(11) { limiter.allow("1.2.3.4") }

        assertTrue(limiter.allow("5.6.7.8"))
    }

    @Test
    fun `the 301st request across 301 keys is denied`() {
        val limiter = LoginRateLimiter(clock)

        val results = (1..301).map { limiter.allow("key-$it") }

        assertEquals(List(300) { true } + false, results)
    }

    @Test
    fun `a full key table denies an unknown key until entries expire`() {
        val limiter = LoginRateLimiter(clock, maxKeys = 3, globalLimit = 1000)
        (1..3).forEach { assertTrue(limiter.allow("k$it")) }

        assertFalse(limiter.allow("k4"))
        assertTrue(limiter.allow("k1"))

        clock.advance(Duration.ofSeconds(61))

        assertTrue(limiter.allow("k4"))
    }
}
