package gg.aquatic.bot.ticket

/** Decides whether a user may open a ticket; the ticket-ban of BOT-13 supplies its own implementation. */
fun interface TicketGate {
    sealed interface Decision {
        data object Allowed : Decision

        data class Denied(val message: String) : Decision
    }

    suspend fun check(userId: Long): Decision

    companion object {
        val AllowAll = TicketGate { Decision.Allowed }
    }
}
