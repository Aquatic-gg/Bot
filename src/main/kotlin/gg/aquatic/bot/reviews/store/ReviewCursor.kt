package gg.aquatic.bot.reviews.store

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64

/** The position after the last review of a page: its sort time (microseconds, as stored) and id. Opaque on the wire. */
data class ReviewCursor(val sortAt: Instant, val id: Long) {
    fun encode(): String {
        val micros = ChronoUnit.MICROS.between(Instant.EPOCH, sortAt)
        return Base64.getUrlEncoder().withoutPadding().encodeToString("$micros$SEPARATOR$id".toByteArray(Charsets.US_ASCII))
    }

    companion object {
        private const val SEPARATOR = ':'
        private const val MAX_LENGTH = 64

        /** The end of year 9999: later instants are beyond what the database can compare. */
        private const val MAX_MICROS = 253_402_300_799_999_999L

        /** The cursor [text] encodes, or null when it is anything else. */
        fun parse(text: String): ReviewCursor? {
            if (text.isEmpty() || text.length > MAX_LENGTH) return null
            val decoded = runCatching { String(Base64.getUrlDecoder().decode(text), Charsets.US_ASCII) }.getOrNull() ?: return null
            val parts = decoded.split(SEPARATOR)
            if (parts.size != 2) return null
            val micros = parts[0].toLongOrNull() ?: return null
            val id = parts[1].toLongOrNull() ?: return null
            if (id < 0 || micros !in 0..MAX_MICROS) return null
            val sortAt = runCatching { Instant.EPOCH.plus(micros, ChronoUnit.MICROS) }.getOrNull() ?: return null
            return ReviewCursor(sortAt, id).takeIf { it.encode() == text }
        }
    }
}
