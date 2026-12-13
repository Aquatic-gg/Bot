package gg.aquatic.bot.command

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DurationInputTest {
    @Test
    fun `hours days and weeks are read`() {
        assertEquals(Duration.ofHours(12), DurationInput.parse("12h"))
        assertEquals(Duration.ofDays(30), DurationInput.parse("30d"))
        assertEquals(Duration.ofDays(28), DurationInput.parse("4w"))
    }

    @Test
    fun `surrounding spaces are ignored`() {
        assertEquals(Duration.ofDays(2), DurationInput.parse("  2d "))
    }

    @Test
    fun `the bounds are one hour and 3650 days, both inclusive`() {
        assertEquals(Duration.ofHours(1), DurationInput.parse("1h"))
        assertEquals(Duration.ofDays(3650), DurationInput.parse("3650d"))
        assertNull(DurationInput.parse("0h"))
        assertNull(DurationInput.parse("3651d"))
        assertNull(DurationInput.parse("9999w"))
    }

    @Test
    fun `anything else is refused`() {
        listOf("", "d", "10", "1.5d", "-3d", "+3d", "12 h", "1m", "1y", "10000d", "5D", "１２h", "30d;", "1d\n2d").forEach {
            assertNull(DurationInput.parse(it), "'$it' must be refused")
        }
    }
}
