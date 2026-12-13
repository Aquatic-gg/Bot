package gg.aquatic.bot.release

/** The channel cannot be reached right now (not connected, channel not visible); a later try may succeed. */
class ReleaseChannelUnavailable(message: String) : RuntimeException(message)
