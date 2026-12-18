package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.stats.source.JsonFields
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import java.time.Instant

/** What one read of a marketplace's latest version came to. Nothing in it comes from the marketplace unchecked. */
sealed interface VersionRead {
    /** A version of 1 to 64 safe characters; [releasedAt] is null when the marketplace gave no plausible time. */
    data class Found(val version: String, val releasedAt: Instant?) : VersionRead

    /** The read failed for [code], a short fixed word that holds no body, URL or credential. */
    data class Failed(val code: String) : VersionRead

    /** The marketplace asked to be left alone for [wait]. */
    data class RateLimited(val wait: Duration) : VersionRead

    companion object {
        private val EARLIEST = Instant.parse("2014-01-01T00:00:00Z")
        private val SLACK = Duration.ofDays(1)

        /** [Found] for a well-formed [version] text, or `Failed("malformed")`; [releasedSeconds] outside 2014 to tomorrow is dropped. */
        fun of(version: String?, releasedSeconds: Long?, now: Instant): VersionRead {
            val checked = version?.let { JsonFields.version(JsonPrimitive(it)) } ?: return Failed(MALFORMED)
            val released = releasedSeconds?.let { seconds ->
                runCatching { Instant.ofEpochSecond(seconds) }.getOrNull()?.takeIf { it >= EARLIEST && it <= now.plus(SLACK) }
            }
            return Found(checked, released)
        }

        const val MALFORMED = "malformed"
    }
}
