package gg.aquatic.bot.ticket

/** [licenseInactive] marks a ticket whose opener has licenses of the product, none of which grants it now. */
data class PriorityResult(val priority: TicketPriority, val licenseInactive: Boolean)
