package gg.aquatic.bot.stats.fetch

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Reads a `Retry-After` header, which is either a number of seconds or an HTTP date. */
object RetryAfter {
    private const val MAX_SECONDS_DIGITS = 9

    /** The wait the header asks for, never negative, or null when it is absent or unreadable. */
    fun parse(value: String?, now: Instant): Duration? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.all { it in '0'..'9' }) return if (text.length <= MAX_SECONDS_DIGITS) text.toLong().seconds else null
        return try {
            val until = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            (until.epochSecond - now.epochSecond).coerceAtLeast(0).seconds
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
