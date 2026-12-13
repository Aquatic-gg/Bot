package gg.aquatic.bot.audit

import org.slf4j.Logger
import java.time.Clock

/**
 * Lets [limit] entries a minute into the audit log for events a stranger can cause at will. The rest are counted, and the
 * count is logged when the minute ends: [closeWindowIfOver] is called by the next [admit] and by a periodic run, so a
 * burst followed by silence is logged as well. [what] names the events in those log lines.
 */
class AuditBurstLimit(
    private val clock: Clock,
    private val limit: Int,
    private val what: String,
    private val logger: Logger,
) {
    private var windowStart = Long.MIN_VALUE / 2
    private var written = 0
    private var dropped = 0

    @Synchronized
    fun admit(): Boolean {
        closeWindowIfOver()
        if (written < limit) {
            written++
            return true
        }
        if (dropped++ == 0) logger.warn("More than {} {} in a minute; the rest are only counted", limit, what)
        return false
    }

    @Synchronized
    fun closeWindowIfOver() {
        val now = clock.millis()
        if (now - windowStart < WINDOW_MILLIS) return
        if (dropped > 0) logger.warn("{} {} were not audited in the last minute", dropped, what)
        windowStart = now
        written = 0
        dropped = 0
    }

    private companion object {
        const val WINDOW_MILLIS = 60_000L
    }
}
