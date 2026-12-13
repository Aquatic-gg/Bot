package gg.aquatic.bot.showcase

/** A message the bot posted; [marked] is true when it carries the showcase footer, so only those are ever swept. */
data class OwnMessage(val id: Long, val marked: Boolean)
