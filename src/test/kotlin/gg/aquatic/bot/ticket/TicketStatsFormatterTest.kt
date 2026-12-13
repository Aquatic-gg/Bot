package gg.aquatic.bot.ticket

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class TicketStatsFormatterTest {
    @Test
    fun `durations read in the largest sensible unit`() {
        val cases = listOf(
            Duration.ofSeconds(59) to "under 1 min",
            Duration.ofMinutes(20) to "20 min",
            Duration.ofMinutes(61) to "1 h 1 min",
            Duration.ofHours(25) to "1 d 1 h",
        )

        for ((value, text) in cases) assertEquals(text, TicketStatsFormatter.duration(value))
    }

    @Test
    fun `no staff reply yet is said instead of a zero`() {
        val text = TicketStatsFormatter.format(TicketStats(0, 0, null, null, emptyList()), 1)

        assertEquals("**Tickets in the last 1 day**\nOpened: 0, closed: 0\nFirst staff reply: no ticket has had one yet", text)
    }

    @Test
    fun `a long staff list is cut and counts those left out`() {
        val staff = (1L..30L).map { StaffTicketCount(it, 1, 0) }

        val lines = TicketStatsFormatter.format(TicketStats(1, 0, null, null, staff), 7).lines()

        assertEquals("and 5 more", lines.last())
        assertEquals(TicketStatsFormatter.MAX_STAFF_LINES, lines.count { it.startsWith("<@") })
    }
}
