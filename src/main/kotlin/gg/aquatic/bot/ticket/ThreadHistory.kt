package gg.aquatic.bot.ticket

/** The messages of a thread, oldest first; [truncated] when it held more than the limit and the oldest were left out. */
data class ThreadHistory(val lines: List<TranscriptLine>, val truncated: Boolean)
