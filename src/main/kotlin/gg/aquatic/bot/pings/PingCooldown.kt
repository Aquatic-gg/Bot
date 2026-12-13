package gg.aquatic.bot.pings

import java.util.concurrent.ConcurrentHashMap

/** Lets one member change their ping roles once per [windowMillis]. Expired entries are dropped, so the map stays small. */
class PingCooldown(
    private val windowMillis: Long = 10_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val lastChange = ConcurrentHashMap<Long, Long>()

    /** Starts the window for [userId] and returns 0, or returns the milliseconds still to wait without starting one. */
    fun admit(userId: Long): Long {
        val now = nowMillis()
        if (lastChange.size > PRUNE_AT) lastChange.values.removeIf { now - it >= windowMillis }
        var wait = 0L
        lastChange.compute(userId) { _, last ->
            val remaining = if (last == null) 0 else last + windowMillis - now
            if (remaining > 0) {
                wait = remaining
                last
            } else {
                now
            }
        }
        return wait
    }

    private companion object {
        const val PRUNE_AT = 1_000
    }
}
