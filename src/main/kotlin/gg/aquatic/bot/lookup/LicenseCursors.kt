package gg.aquatic.bot.lookup

import gg.aquatic.bot.license.LicenseCursor
import gg.aquatic.bot.license.LicenseSort
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The opaque text of a [LicenseCursor]: `n:<id>` for the newest sort, `e:<expiry in epoch microseconds or ->:<id>` for the expiry sort. */
object LicenseCursors {
    private val SHAPE = Regex("^(n:[0-9]{1,19}|e:([0-9]{1,17}|-):[0-9]{1,19})$")

    fun encode(cursor: LicenseCursor): String = when (cursor) {
        is LicenseCursor.Newest -> "n:${cursor.id}"
        is LicenseCursor.Expiry -> "e:${cursor.expiresAt?.let { ChronoUnit.MICROS.between(Instant.EPOCH, it) } ?: "-"}:${cursor.id}"
    }

    /** The cursor [raw] names, or null when it is malformed or belongs to the other sort. */
    fun decode(raw: String, sort: LicenseSort): LicenseCursor? {
        if (!SHAPE.matches(raw)) return null
        val parts = raw.split(':')
        return when (parts[0]) {
            "n" -> if (sort == LicenseSort.NEWEST) parts[1].toLongOrNull()?.let { LicenseCursor.Newest(it) } else null
            else -> {
                if (sort != LicenseSort.EXPIRY) return null
                val id = parts[2].toLongOrNull() ?: return null
                if (parts[1] == "-") return LicenseCursor.Expiry(null, id)
                val micros = parts[1].toLongOrNull() ?: return null
                LicenseCursor.Expiry(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), id)
            }
        }
    }
}
