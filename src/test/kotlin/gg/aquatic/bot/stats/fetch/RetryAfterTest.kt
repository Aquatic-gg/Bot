package gg.aquatic.bot.stats.fetch

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class RetryAfterTest {
    private val now = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `seconds and an HTTP date both give the wait`() {
        assertEquals(120.seconds, RetryAfter.parse("120", now))
        assertEquals(90.seconds, RetryAfter.parse("Thu, 01 Jan 2026 12:01:30 GMT", now))
    }

    @Test
    fun `a date in the past is no wait and unreadable values are no answer`() {
        assertEquals(0.seconds, RetryAfter.parse("Thu, 01 Jan 2026 11:00:00 GMT", now))
        for (value in listOf(null, "", "soon", "-5", "99999999999999999999", "12 s")) {
            assertNull(RetryAfter.parse(value, now), "$value")
        }
    }
}
