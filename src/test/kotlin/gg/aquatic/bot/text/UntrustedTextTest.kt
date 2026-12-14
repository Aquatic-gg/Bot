package gg.aquatic.bot.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UntrustedTextTest {
    @Test
    fun `mention syntax is made inert`() {
        val cases = mapOf(
            "@everyone" to "@\u200Beveryone",
            "ping @here now" to "ping @\u200Bhere now",
            "<@123>" to "<@\u200B123>",
            "<@&456>" to "<@\u200B&456>",
        )

        cases.forEach { (raw, expected) -> assertEquals(expected, UntrustedText.clean(raw, 100), raw) }
    }

    @Test
    fun `control characters go while line breaks and tabs stay`() {
        assertEquals("a\nb\tc", UntrustedText.clean("a\r\nb\tc\u0000\u0007\u001B", 100))
    }

    @Test
    fun `blank text becomes empty`() {
        assertEquals("", UntrustedText.clean(" \n\t ", 100))
    }

    @Test
    fun `a long text is cut without splitting a surrogate pair`() {
        val raw = "x".repeat(3498) + "😀" + "y".repeat(100)

        val text = UntrustedText.clean(raw, 3500)

        assertEquals("x".repeat(3498) + "…", text)
        assertTrue(text.length <= 3500)
        assertFalse(Character.isHighSurrogate(text[text.length - 2]))
    }

    @Test
    fun `an emoji that fits is kept whole`() {
        assertEquals("ab😀", UntrustedText.clean("ab😀", 4))
    }
}
