package gg.aquatic.bot.stats.fetch

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class HostThrottleTest {
    private var now = 1_000_000L
    private val pauses = mutableListOf<Long>()
    private val throttle = HostThrottle(minGapMillis = 1_000, nowMillis = { now }, pause = { pauses += it; now += it })

    @Test
    fun `a host that asked to be left alone is paused for exactly that long, other hosts are not`() {
        throttle.pauseFor("api.example.com", 2.minutes)

        assertEquals(2.minutes, throttle.pausedFor("api.example.com"))
        assertNull(throttle.pausedFor("other.example.com"))
        now += 2.minutes.inWholeMilliseconds
        assertNull(throttle.pausedFor("api.example.com"))
    }

    @Test
    fun `a pause is capped at an hour and a shorter later one never shortens it`() {
        throttle.pauseFor("api.example.com", 48.hours)
        throttle.pauseFor("api.example.com", 5.seconds)

        assertEquals(1.hours, throttle.pausedFor("api.example.com"))
    }

    @Test
    fun `requests to one host are spaced by the gap and the first is not delayed`() {
        runBlocking {
            throttle.pace("api.example.com")
            throttle.pace("api.example.com")
            throttle.pace("api.example.com")
            throttle.pace("other.example.com")
        }

        assertEquals(listOf(1_000L, 1_000L), pauses)
    }
}
