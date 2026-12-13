package gg.aquatic.bot.ticket

/** [staffDiscordId] is null once the staff member's Discord id has been erased. */
data class StaffTicketCount(val staffDiscordId: Long?, val claimed: Int, val closed: Int)
