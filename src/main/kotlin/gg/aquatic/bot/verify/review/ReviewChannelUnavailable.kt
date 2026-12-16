package gg.aquatic.bot.verify.review

/** The review channel was unavailable or permission was refused. No message was sent. */
class ReviewChannelUnavailable(message: String) : RuntimeException(message)
