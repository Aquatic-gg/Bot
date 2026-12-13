package gg.aquatic.bot.api.write

import java.time.Clock
import java.time.Duration

/**
 * Remembers the signatures accepted in the last [window], which is longer than twice the allowed clock skew, so a
 * captured call cannot be sent again. Bounded: when [capacity] live entries are held it admits nothing new
 * rather than forgetting one, so a flood cannot make an old signature usable again.
 */
class ReplayGuard(
    private val clock: Clock,
    private val window: Duration = Duration.ofSeconds(120),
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
}
