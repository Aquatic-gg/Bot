package gg.aquatic.bot.panel.session

import gg.aquatic.bot.panel.auth.Permission
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * In-memory staff sessions keyed by the SHA-256 of the cookie value. Single-key changes are atomic map operations;
 * [create] serializes eviction and the global cap under a lock that never wraps suspending or IO work.
 */
class SessionStore(
    private val clock: Clock,
    private val idleTimeout: Duration = IDLE_TIMEOUT,
    private val absoluteTimeout: Duration = ABSOLUTE_TIMEOUT,
    private val maxPerUser: Int = MAX_PER_USER,
    private val maxTotal: Int = MAX_TOTAL,
) {
    private val sessions = ConcurrentHashMap<String, StaffSession>()
    private val createLock = ReentrantLock()

    fun create(userId: Long, roleIds: Set<Long>, permissions: Set<Permission>): NewSession {
        val cookie = SecureTokens.newToken()
        val now = clock.instant()
        val session = StaffSession(
            handle = SecureTokens.newToken(),
            userId = userId,
            roleIds = roleIds,
            permissions = permissions,
            csrfToken = SecureTokens.newToken(),
            createdAt = now,
            lastSeenAt = now,
            rolesCheckedAt = now,
        )
        createLock.withLock {
            sweep()
            val own = sessions.entries.filter { it.value.userId == userId }.sortedBy { it.value.createdAt }
            own.take((own.size - maxPerUser + 1).coerceAtLeast(0)).forEach { sessions.remove(it.key) }
            val overflow = sessions.size - maxTotal + 1
            if (overflow > 0) {
                sessions.entries.sortedBy { it.value.createdAt }.take(overflow).forEach { sessions.remove(it.key) }
            }
            sessions[SecureTokens.sha256Hex(cookie)] = session
        }
        return NewSession(cookie, session)
    }

    /** The live session for [cookie], with its idle clock restarted; expired sessions are removed. */
    fun resolve(cookie: String): StaffSession? {
        val now = clock.instant()
        return sessions.computeIfPresent(SecureTokens.sha256Hex(cookie)) { _, session ->
            if (expired(session, now)) null else session.copy(lastSeenAt = now)
        }
    }

    /** Replaces the session in place; a session that was invalidated meanwhile stays gone. */
    fun update(cookie: String, transform: (StaffSession) -> StaffSession): StaffSession? {
        val now = clock.instant()
        return sessions.computeIfPresent(SecureTokens.sha256Hex(cookie)) { _, session ->
            if (expired(session, now)) null else transform(session)
        }
    }

    fun invalidate(cookie: String) {
        sessions.remove(SecureTokens.sha256Hex(cookie))
    }

    /** Ends the session with [handle]; true when one was live. */
    fun revoke(handle: String): Boolean {
        val key = sessions.entries.firstOrNull { it.value.handle == handle }?.key ?: return false
        return sessions.remove(key) != null
    }

    fun list(): List<StaffSession> {
        val now = clock.instant()
        return sessions.values.filter { !expired(it, now) }.sortedBy { it.createdAt }
    }

    /** Removes expired sessions and returns how many went. */
    fun sweep(): Int {
        val now = clock.instant()
        var removed = 0
        for (key in sessions.keys.toList()) {
            sessions.computeIfPresent(key) { _, session ->
                if (expired(session, now)) {
                    removed++
                    null
                } else {
                    session
                }
            }
        }
        return removed
    }

    fun clear() {
        sessions.clear()
    }

    private fun expired(session: StaffSession, now: Instant): Boolean =
        Duration.between(session.lastSeenAt, now) >= idleTimeout ||
            Duration.between(session.createdAt, now) >= absoluteTimeout

    companion object {
        val IDLE_TIMEOUT: Duration = Duration.ofMinutes(30)
        val ABSOLUTE_TIMEOUT: Duration = Duration.ofHours(8)
        const val MAX_PER_USER = 5
        const val MAX_TOTAL = 1000
    }
}
