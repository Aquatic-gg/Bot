package gg.aquatic.bot.reviews

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReviewTextTest {
    @Test
    fun `line breaks become newlines and every other control is dropped`() {
        assertEquals("a\nb\nc", ReviewText.clean("a\r\nb\nc"))
        assertEquals("abcd", ReviewText.clean("a\u0000b\u0007c\rd"))
        assertEquals("tab", ReviewText.clean("t\u0009a\u007Fb"))
    }

    @Test
    fun `text is stored in NFC and an unpaired surrogate is dropped`() {
        assertEquals("\u00E9", ReviewText.clean("e\u0301"))
        assertEquals("ab", ReviewText.clean("a\uD800b"))
        assertEquals("a\uD83D\uDE00b", ReviewText.clean("a\uD83D\uDE00b"))
    }

    @Test
    fun `text is cut at 10000 code points, not in the middle of an emoji`() {
        val emoji = "\uD83D\uDE00"

        val cut = ReviewText.clean(emoji.repeat(10_001))

        assertEquals(10_000, cut.codePointCount(0, cut.length))
        assertEquals(emoji.repeat(10_000), cut)
        assertEquals("x".repeat(10_000), ReviewText.clean("x".repeat(10_000)))
    }

    @Test
    fun `an author is trimmed and 1 to 64 characters without controls`() {
        assertEquals("Steve", ReviewText.author("  Steve "))
        assertEquals("x".repeat(64), ReviewText.author("x".repeat(64)))
        assertNull(ReviewText.author("x".repeat(65)))
        assertNull(ReviewText.author("   "))
        assertNull(ReviewText.author("St\u0007eve"))
        assertNull(ReviewText.author("Ste\nve"))
    }
}
