package gg.aquatic.bot.ticket

import java.time.Instant

/** One line of the staff queue; no message, transcript, log link or version is ever read into it. A null Discord id is an erased member. */
data class QueueRow(
    val id: Long,
    val state: TicketStatus,
    val productId: Long,
    val categoryId: Long?,
    val openedAt: Instant,
    val lastActivityAt: Instant,
    val threadId: Long?,
    val openerDiscordId: Long?,
    val claimerDiscordId: Long?,
    val claimed: Boolean,
)
