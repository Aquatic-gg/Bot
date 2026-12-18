package gg.aquatic.bot.reviews.store

import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReviewCursorTest {
    private fun token(micros: Long, id: Long = 1) =
        Base64.getUrlEncoder().withoutPadding().encodeToString("$micros:$id".toByteArray(Charsets.US_ASCII))

    @Test
    fun `a cursor round-trips`() {
        val cursor = ReviewCursor(Instant.parse("2026-03-04T05:06:07.123456Z"), 41)

        assertEquals(cursor, ReviewCursor.parse(cursor.encode()))
    }

    @Test
    fun `a time the database cannot compare is rejected as garbage`() {
        assertNull(ReviewCursor.parse(token(Long.MIN_VALUE)))
        assertNull(ReviewCursor.parse(token(-1)))
        assertNull(ReviewCursor.parse(token(253_402_300_800_000_000L)))
        assertNull(ReviewCursor.parse(token(Long.MAX_VALUE)))
    }
}
