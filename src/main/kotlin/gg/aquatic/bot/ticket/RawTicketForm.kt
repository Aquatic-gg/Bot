package gg.aquatic.bot.ticket

/** The values of the opening modal as Discord sent them: unchecked, and null or blank for an optional field left empty. */
data class RawTicketForm(
    val product: String?,
    val mcVersion: String?,
    val serverSoftware: String?,
    val pluginVersion: String?,
    val logLink: String?,
)
