package gg.aquatic.bot.showcase

/** The bot's messages found in the channel history; [truncated] says the history was longer than what was read. */
data class OwnMessages(val messages: List<OwnMessage>, val truncated: Boolean) {
    val ids: Set<Long> = messages.mapTo(HashSet()) { it.id }
}
