package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.panel.session.SecureTokens
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Pending logins: a random state token mapped to the page to return to, single use, expiring. */
class LoginStates(
    private val clock: Clock,
    private val ttl: Duration = TTL,
    private val capacity: Int = CAPACITY,
) {
    private class Pending(val next: String, val expiresAt: Instant)

    private val pending = ConcurrentHashMap<String, Pending>()
    private val createLock = ReentrantLock()

    /** The new state token, or null when [capacity] live states exist (the panel then answers 503). */
    fun create(next: String): String? {
        val token = SecureTokens.newToken()
        val now = clock.instant()
        createLock.withLock {
            if (pending.size >= capacity) prune(now)
            if (pending.size >= capacity) return null
            pending[SecureTokens.sha256Hex(token)] = Pending(next, now.plus(ttl))
        }
        return token
    }

    /** The stored return target when [token] is live; the state is gone afterwards either way. */
    fun consume(token: String): String? {
        val entry = pending.remove(SecureTokens.sha256Hex(token)) ?: return null
        return entry.next.takeIf { clock.instant().isBefore(entry.expiresAt) }
    }

    /** Drops the expired states and returns how many there were. */
    fun sweep(): Int {
        val before = pending.size
        prune(clock.instant())
        return before - pending.size
    }

    fun size(): Int = pending.size

    fun clear() {
        pending.clear()
    }

    private fun prune(now: Instant) {
        pending.entries.removeIf { !now.isBefore(it.value.expiresAt) }
    }

    companion object {
        val TTL: Duration = Duration.ofMinutes(10)

        /** Above what the global login limit can create within one [TTL] (300 per minute x 10 minutes = 3000). */
        const val CAPACITY = 5000
    }
}
