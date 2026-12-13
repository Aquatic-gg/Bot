package gg.aquatic.bot.panel.auth

import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Fixed-window limit per key plus one global limit. A full key table denies unknown keys (fail closed). */
class LoginRateLimiter(
    private val clock: Clock,
    private val perKeyLimit: Int = PER_KEY_LIMIT,
    private val globalLimit: Int = GLOBAL_LIMIT,
    private val maxKeys: Int = MAX_KEYS,
    private val windowMillis: Long = WINDOW_MILLIS,
) {
    private data class Window(val start: Long, val count: Int)

    private val perKey = ConcurrentHashMap<String, Window>()
    private val global = AtomicReference(Window(0, 0))
    private val newKeyLock = ReentrantLock()

    fun allow(key: String): Boolean {
        val now = clock.millis()
        val keyAllowed = if (perKey.containsKey(key)) {
            hit(key, now)
        } else {
            newKeyLock.withLock {
                if (perKey.size >= maxKeys) prune(now)
                if (perKey.size >= maxKeys && !perKey.containsKey(key)) false else hit(key, now)
            }
        }
        return keyAllowed && hitGlobal(now)
    }

    private fun hit(key: String, now: Long): Boolean {
        var allowed = false
        perKey.compute(key) { _, window ->
            val next = step(window, now, perKeyLimit)
            allowed = next != null
            next ?: window
        }
        return allowed
    }

    private fun hitGlobal(now: Long): Boolean {
        while (true) {
            val current = global.get()
            val next = step(current, now, globalLimit) ?: return false
            if (global.compareAndSet(current, next)) return true
        }
    }

    /** The window after one more hit, or null when the limit is already reached. */
    private fun step(window: Window?, now: Long, limit: Int): Window? = when {
        window == null || now - window.start >= windowMillis -> Window(now, 1)
        window.count < limit -> window.copy(count = window.count + 1)
        else -> null
    }

    private fun prune(now: Long) {
        perKey.entries.removeIf { now - it.value.start >= windowMillis }
    }

    companion object {
        const val PER_KEY_LIMIT = 10
        const val GLOBAL_LIMIT = 300
        const val MAX_KEYS = 10_000
        const val WINDOW_MILLIS = 60_000L
    }
}
