package gg.aquatic.bot.ticket

/** What a user reported when opening a ticket, already validated by [TicketForm]. */
data class NewTicket(
    val openerDiscordId: Long,
    val productId: Long,
    val mcVersion: String,
    val serverSoftware: String,
    val pluginVersion: String,
    val logLink: String?,
)
