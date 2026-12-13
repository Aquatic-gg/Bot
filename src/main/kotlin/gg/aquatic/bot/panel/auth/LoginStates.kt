package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.panel.session.SecureTokens
import java.time.Clock
import java.time.Duration
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Pending logins: a random state token mapped to the page to return to and the PKCE verifier, single use, expiring.
 * The verifier stays on the server; only its S256 challenge goes to the browser.
 */
class LoginStates(
    private val clock: Clock,
    private val ttl: Duration = TTL,
    private val capacity: Int = CAPACITY,
) {
    /** A new login: the [state] token for the cookie and URL, the S256 [challenge] for Discord's authorize URL. */
    class Started(val state: String, val challenge: String)

    /** A live login handed back by [consume]. */
    class Pending(val next: String, val verifier: String)

    private class Entry(val next: String, val verifier: String, val expiresAt: Instant)

    private val pending = ConcurrentHashMap<String, Entry>()
    private val createLock = ReentrantLock()

    /** The new login, or null when [capacity] live states exist (the panel then answers 503). */
    fun create(next: String): Started? {
        val token = SecureTokens.newToken()
        val verifier = SecureTokens.newToken()
        val now = clock.instant()
        createLock.withLock {
            if (pending.size >= capacity) prune(now)
            if (pending.size >= capacity) return null
            pending[SecureTokens.sha256Hex(token)] = Entry(next, verifier, now.plus(ttl))
        }
        return Started(token, challengeOf(verifier))
    }

    /** The return target and verifier when [token] is live; the state is gone afterwards either way. */
    fun consume(token: String): Pending? {
        val entry = pending.remove(SecureTokens.sha256Hex(token)) ?: return null
        if (!clock.instant().isBefore(entry.expiresAt)) return null
        return Pending(entry.next, entry.verifier)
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
        /** RFC 7636 `S256`: base64url without padding of the SHA-256 of the ASCII verifier. */
        fun challengeOf(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        val TTL: Duration = Duration.ofMinutes(10)

        /** Above what the global login limit can create within one [TTL] (300 per minute x 10 minutes = 3000). */
        const val CAPACITY = 5000
    }
}
