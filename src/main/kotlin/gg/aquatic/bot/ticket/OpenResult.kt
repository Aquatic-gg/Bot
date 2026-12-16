package gg.aquatic.bot.ticket

sealed interface OpenResult {
    data class Opened(val ticket: Ticket) : OpenResult

    data class LimitReached(val maxOpen: Int) : OpenResult

    data object Banned : OpenResult
}
