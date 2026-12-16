package gg.aquatic.bot.marketplace.poll

import java.time.Instant

/** Where a marketplace's poller stopped: the last purchase id it handled, and until when a rate limit pauses it. */
data class PollState(val cursorId: Long, val pausedUntil: Instant?)
