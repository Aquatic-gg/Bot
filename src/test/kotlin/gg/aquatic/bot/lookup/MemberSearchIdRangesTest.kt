package gg.aquatic.bot.lookup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemberSearchIdRangesTest {
    @Test
    fun `a prefix stands for one interval per id length up to nineteen digits`() {
        val ranges = MemberSearch.idRanges("12")

        assertEquals(18, ranges.size)
        assertEquals(12L..12L, ranges.first())
        assertEquals(120L..129L, ranges[1])
        assertEquals(120_000_000_000_000_000L..129_999_999_999_999_999L, ranges[16])
    }

    @Test
    fun `an interval past the Long range is cut at it or dropped`() {
        val cut = MemberSearch.idRanges("92233720368547758")
        assertEquals(Long.MAX_VALUE, cut.last().last)
        assertTrue(cut.all { it.first <= it.last })

        assertEquals(emptyList(), MemberSearch.idRanges("9999999999999999999"))
        val dropped = MemberSearch.idRanges("9999999999999999")
        assertEquals(3, dropped.size)
        assertEquals(999_999_999_999_999_900L..999_999_999_999_999_999L, dropped.last())
    }

    @Test
    fun `a leading zero, too many digits or a non-digit match no id`() {
        assertEquals(emptyList(), MemberSearch.idRanges("0123"))
        assertEquals(emptyList(), MemberSearch.idRanges("12345678901234567890"))
        assertEquals(emptyList(), MemberSearch.idRanges("12a"))
    }
}
