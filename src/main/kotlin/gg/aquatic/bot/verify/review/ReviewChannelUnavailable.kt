package gg.aquatic.bot.verify.review

/** The review channel could not be reached: the bot is not connected, or the channel is gone. */
class ReviewChannelUnavailable(message: String) : RuntimeException(message)
