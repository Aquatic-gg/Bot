package gg.aquatic.bot.ticket

/** Custom ids of the ticket components: `ticket:<verb>[:<ticket id>[:<rating>]]`, so no state lives in memory. */
object TicketCustomId {
    const val PREFIX = "ticket"
    const val OPEN = "open"
    const val CLAIM = "claim"
    const val CLOSE = "close"
    const val RATE = "rate"

    fun open(): String = "$PREFIX:$OPEN"

    fun claim(ticketId: Long): String = "$PREFIX:$CLAIM:$ticketId"

    fun close(ticketId: Long): String = "$PREFIX:$CLOSE:$ticketId"

    fun rate(ticketId: Long, rating: Int): String = "$PREFIX:$RATE:$ticketId:$rating"
}
