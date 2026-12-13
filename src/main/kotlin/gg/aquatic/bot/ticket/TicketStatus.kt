package gg.aquatic.bot.ticket

/** A ticket is [PENDING] from its row to its thread, [OPEN] while the thread is live and [CLOSED] for good. */
enum class TicketStatus { PENDING, OPEN, CLOSED }
