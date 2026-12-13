package gg.aquatic.bot.ticket

/** A created private thread; [openerAdded] is false when Discord refused to add the opener, who then cannot see it. */
data class ThreadCreation(val threadId: Long, val openerAdded: Boolean)
