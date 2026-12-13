package gg.aquatic.bot.reconcile

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lets at most [changes] role changes through per [windowMillis], so a bulk pass never bursts into Discord's rate limit.
 * [nowMillis] and [pause] are injected so tests run on a virtual clock.
 */
class RoleChangeLimiter(
    private val changes: Int = 5,
    private val windowMillis: Long = 1_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    init {
        require(changes > 0) { "changes must be positive" }
        require(windowMillis > 0) { "windowMillis must be positive" }
    }

    private val lock = Mutex()
    private val recent = ArrayDeque<Long>()

    /** Suspends until one more change is allowed, then counts it. */
    suspend fun acquire() {
        lock.withLock {
            if (recent.size == changes) {
                val wait = recent.first() + windowMillis - nowMillis()
                if (wait > 0) pause(wait)
                recent.removeFirst()
            }
            recent.addLast(nowMillis())
        }
    }
}
