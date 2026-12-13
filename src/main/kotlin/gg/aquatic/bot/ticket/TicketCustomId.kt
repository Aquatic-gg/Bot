package gg.aquatic.bot.ticket

/** Custom ids of the ticket components: `ticket:<verb>[:<ticket id>[:<rating>]]`, so no state lives in memory. */
object TicketCustomId {
    const val PREFIX = "ticket"
    const val OPEN = "open"
    const val CLAIM = "claim"
    const val CLOSE = "close"
    const val RATE = "rate"

    private const val MAX_ID_DIGITS = 18

    /** A parsed id; every value is checked, because a custom id is client input once it comes back in an event. */
    sealed interface Action {
        data object Open : Action

        data class Claim(val ticketId: Long) : Action

        data class Close(val ticketId: Long) : Action

        data class Rate(val ticketId: Long, val rating: Int) : Action
    }

    fun open(): String = "$PREFIX:$OPEN"

    fun claim(ticketId: Long): String = "$PREFIX:$CLAIM:$ticketId"

    fun close(ticketId: Long): String = "$PREFIX:$CLOSE:$ticketId"

    fun rate(ticketId: Long, rating: Int): String = "$PREFIX:$RATE:$ticketId:$rating"

    /** Whether the id belongs to the tickets at all, so an id of another feature is left alone. */
    fun isTicket(customId: String): Boolean = customId == PREFIX || customId.startsWith("$PREFIX:")

    /** The action of a ticket id, or null for a malformed one: a wrong part count, an unknown verb, a non-numeric or oversized number. */
    fun parse(customId: String): Action? {
        val parts = customId.split(':')
        if (parts.first() != PREFIX) return null
        return when (parts.getOrNull(1)) {
            OPEN -> Action.Open.takeIf { parts.size == 2 }
            CLAIM -> if (parts.size == 3) number(parts[2])?.let(Action::Claim) else null
            CLOSE -> if (parts.size == 3) number(parts[2])?.let(Action::Close) else null
            RATE -> if (parts.size == 4) parseRate(parts[2], parts[3]) else null
            else -> null
        }
    }

    private fun parseRate(ticket: String, rating: String): Action.Rate? {
        val id = number(ticket) ?: return null
        val value = number(rating) ?: return null
        if (value !in TicketStore.MIN_RATING..TicketStore.MAX_RATING) return null
        return Action.Rate(id, value.toInt())
    }

    private fun number(text: String): Long? {
        if (text.isEmpty() || text.length > MAX_ID_DIGITS || !text.all { it in '0'..'9' }) return null
        return text.toLong().takeIf { it > 0 }
    }
}
