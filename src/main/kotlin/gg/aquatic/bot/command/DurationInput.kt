package gg.aquatic.bot.command

import java.time.Duration

/** A staff-typed span such as `12h`, `30d` or `4w`: one to four digits and a unit, between an hour and 3650 days. */
object DurationInput {
    private val FORMAT = Regex("^(\\d{1,4})([hdw])$")
    private val MIN = Duration.ofHours(1)
    private val MAX = Duration.ofDays(3650)

    /** The span [raw] names, or null when it is malformed or out of bounds. */
    fun parse(raw: String): Duration? {
        val match = FORMAT.matchEntire(raw.trim()) ?: return null
        val amount = match.groupValues[1].toLong()
        val span = when (match.groupValues[2]) {
            "h" -> Duration.ofHours(amount)
            "d" -> Duration.ofDays(amount)
            else -> Duration.ofDays(amount * DAYS_PER_WEEK)
        }
        return span.takeIf { it >= MIN && it <= MAX }
    }

    private const val DAYS_PER_WEEK = 7L
}
