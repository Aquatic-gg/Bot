package gg.aquatic.bot.ticket

import java.time.Duration

/** Figures for tickets since a point in time; the reply times are from opening to the first staff message. */
data class TicketStats(
    val opened: Int,
    val closed: Int,
    val medianFirstReply: Duration?,
    val p90FirstReply: Duration?,
    val staff: List<StaffTicketCount>,
)
