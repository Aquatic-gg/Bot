package gg.aquatic.bot.ticket

/** Checks availability before the form is parsed. [TicketStore.open] enforces bans on the selected product. */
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
