package gg.aquatic.bot.command

import java.util.concurrent.ConcurrentHashMap

/** Lets one member act once per [windowMillis]. Expired entries are dropped, so the map stays small. */
class MemberCooldown(
    private val windowMillis: Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val lastAction = ConcurrentHashMap<Long, Long>()

    /** Starts the window for [userId] and returns 0, or returns the milliseconds still to wait without starting one. */
    fun admit(userId: Long): Long {
        val now = nowMillis()
        if (lastAction.size > PRUNE_AT) lastAction.values.removeIf { now - it >= windowMillis }
        var wait = 0L
        lastAction.compute(userId) { _, last ->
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
