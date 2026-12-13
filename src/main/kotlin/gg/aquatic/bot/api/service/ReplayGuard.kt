package gg.aquatic.bot.api.service

import java.time.Clock
import java.time.Duration

/**
 * Remembers a signature for as long as its timestamp can still pass [RequestSignature]: that check accepts whole seconds
 * up to [RequestSignature.MAX_SKEW_SECONDS] either side of now, so one timestamp is usable for just under
 * 2 * skew + 1 seconds, and the default window adds a second of margin. Bounded: when [capacity] live entries are
 * held it admits nothing new rather than forgetting one, so a flood cannot make an old signature usable again.
 */
class ReplayGuard(
    private val clock: Clock,
    private val window: Duration = DEFAULT_WINDOW,
    private val capacity: Int = 10_000,
) {
    enum class Outcome { FRESH, REPLAY, FULL }

    // Insertion order is expiry order, so expired entries are always at the front.
    private val seen = LinkedHashMap<String, Long>()

    @Synchronized
    fun admit(signature: String): Outcome {
        val now = clock.millis()
        val iterator = seen.entries.iterator()
        while (iterator.hasNext() && iterator.next().value <= now) iterator.remove()
        if (signature in seen) return Outcome.REPLAY
        if (seen.size >= capacity) return Outcome.FULL
        seen[signature] = now + window.toMillis()
        return Outcome.FRESH
    }

    companion object {
        val DEFAULT_WINDOW: Duration = Duration.ofSeconds(2 * RequestSignature.MAX_SKEW_SECONDS + 2)
    }
}
