package gg.aquatic.bot.reviewfeed.channel

/** A message the bot itself sent to the feed channel; [footer] is the embed footer, null when the message has none. */
data class FeedMessage(val id: Long, val footer: String?)
