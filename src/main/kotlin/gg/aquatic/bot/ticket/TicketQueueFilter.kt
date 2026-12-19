package gg.aquatic.bot.ticket

import java.time.Instant

/**
 * What the staff queue lists: one [State], narrowed by ticket id, opener, product, category, claimer and opening time.
 * [ticketId] and [openerId] (a Discord user id) are only meaningful together with a state that spans every listed status.
 */
data class TicketQueueFilter(
    val state: State = State.OPEN,
    val productId: Long? = null,
    val categoryId: Long? = null,
    val assigneeId: Long? = null,
    val openedBefore: Instant? = null,
    val ticketId: Long? = null,
    val openerId: Long? = null,
) {
    enum class State(internal val statuses: List<TicketStatus>) {
        OPEN(listOf(TicketStatus.OPEN)),
        CLOSED(listOf(TicketStatus.CLOSED)),
        ANY(listOf(TicketStatus.OPEN, TicketStatus.CLOSED)),
    }
}
