package gg.aquatic.bot.ticket

import java.time.Duration

/** The staff-only text of `/ticket stats`. Staff appear as mentions, which the command sends without letting them ping. */
object TicketStatsFormatter {
    const val MAX_STAFF_LINES = 25

    fun format(stats: TicketStats, days: Int): String {
        val lines = mutableListOf(
            "**Tickets in the last $days ${if (days == 1) "day" else "days"}**",
            "Opened: ${stats.opened}, closed: ${stats.closed}",
            replies(stats),
        )
        if (stats.staff.isNotEmpty()) {
            lines += "Staff, claimed / closed:"
            stats.staff.take(MAX_STAFF_LINES).forEach { lines += "${it.staffDiscordId?.let { id -> "<@$id>" } ?: "erased member"}: ${it.claimed} / ${it.closed}" }
            if (stats.staff.size > MAX_STAFF_LINES) lines += "and ${stats.staff.size - MAX_STAFF_LINES} more"
        }
        return lines.joinToString("\n")
    }

    fun duration(value: Duration): String {
        val minutes = value.toMinutes()
        return when {
            minutes < 1 -> "under 1 min"
            minutes < MINUTES_PER_HOUR -> "$minutes min"
            minutes < MINUTES_PER_DAY -> "${minutes / MINUTES_PER_HOUR} h ${minutes % MINUTES_PER_HOUR} min"
            else -> "${minutes / MINUTES_PER_DAY} d ${minutes % MINUTES_PER_DAY / MINUTES_PER_HOUR} h"
        }
    }

    private fun replies(stats: TicketStats): String {
        val median = stats.medianFirstReply ?: return "First staff reply: no ticket has had one yet"
        val p90 = stats.p90FirstReply ?: median
        return "First staff reply: median ${duration(median)}, 90th percentile ${duration(p90)}"
    }

    private const val MINUTES_PER_HOUR = 60L
    private const val MINUTES_PER_DAY = 1_440L
}
