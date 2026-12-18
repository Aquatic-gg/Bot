package gg.aquatic.bot.ticket

import java.time.Instant

/** What the staff queue lists: one [State], narrowed by product, category, claimer and opening time. */
data class TicketQueueFilter(
    val state: State = State.OPEN,
    val productId: Long? = null,
    val categoryId: Long? = null,
    val assigneeId: Long? = null,
    val openedBefore: Instant? = null,
) {
    enum class State(internal val status: TicketStatus) {
        OPEN(TicketStatus.OPEN),
        CLOSED(TicketStatus.CLOSED),
    }
}
