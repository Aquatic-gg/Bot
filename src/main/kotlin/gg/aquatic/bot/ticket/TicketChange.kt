package gg.aquatic.bot.ticket

/** The outcome of a claim or close: a write that finds the ticket in another state changes nothing. */
sealed interface TicketChange {
    data class Changed(val ticket: Ticket) : TicketChange

    /** The ticket exists but is not in a state the change applies to; [ticket] is how it is now. */
    data class Unchanged(val ticket: Ticket) : TicketChange

    data object Missing : TicketChange
}
