package gg.aquatic.bot.ticket

/** What the first message of a ticket thread shows; the texts are the opener's and are escaped when posted. */
data class OpeningMessage(
    val ticketId: Long,
    val openerId: Long,
    val supportRoleId: Long,
    val productName: String,
    val priority: TicketPriority,
    val licenseInactive: Boolean,
    val mcVersion: String,
    val serverSoftware: String,
    val pluginVersion: String,
    val logLink: String?,
)
