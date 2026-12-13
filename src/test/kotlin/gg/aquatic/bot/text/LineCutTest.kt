package gg.aquatic.bot.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LineCutTest {
    @Test
    fun `a line within the limit is returned unchanged`() {
        assertEquals("abcde", LineCut.cut("abcde", 5))
    }

    @Test
    fun `a long line is cut to the limit with an ellipsis`() {
        assertEquals("abcd…", LineCut.cut("abcdefgh", 5))
    }

    @Test
    fun `an emoji straddling the cut is dropped whole, never split`() {
        val text = "abc" + "😀" + "tail"

        val cut = LineCut.cut(text, 5)

        assertEquals("abc…", cut)
        assertFalse(cut.any { Character.isSurrogate(it) })
    }

    @Test
    fun `an emoji ending exactly at the cut is kept`() {
        val cut = LineCut.cut("ab" + "😀" + "tail", 5)

        assertEquals("ab😀…", cut)
        assertTrue(cut.length <= 5)
    }
}
