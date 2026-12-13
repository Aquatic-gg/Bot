package gg.aquatic.bot.stats.fetch

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps requests to one host polite: at least [minGapMillis] between two of them, and none at all while the host has
 * asked to be left alone. Hosts come from the callers' fixed allowlists, so the maps stay small.
 * [nowMillis] and [pause] are injected so tests run on a virtual clock.
 */
class HostThrottle(
    private val minGapMillis: Long = 1_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val nextSlot = ConcurrentHashMap<String, Long>()
    private val pausedUntil = ConcurrentHashMap<String, Long>()

    /** How much longer [host] has asked to be left alone, or null when requests may go out. */
    fun pausedFor(host: String): Duration? {
        val remaining = (pausedUntil[host] ?: return null) - nowMillis()
        return if (remaining > 0) remaining.milliseconds else null
    }

    /** Leaves [host] alone for [wait], at most [MAX_PAUSE]; a longer pause already in place stays. */
    fun pauseFor(host: String, wait: Duration) {
        val until = nowMillis() + wait.coerceAtMost(MAX_PAUSE).inWholeMilliseconds
        pausedUntil.merge(host, until, ::maxOf)
    }

    /** Suspends until a request to [host] is polite, and counts it. */
    suspend fun pace(host: String) {
        val now = nowMillis()
        var slot = now
        nextSlot.compute(host) { _, taken ->
            slot = maxOf(now, taken ?: now)
            slot + minGapMillis
        }
        if (slot > now) pause(slot - now)
    }

    companion object {
        val MAX_PAUSE = 1.hours
    }
}
