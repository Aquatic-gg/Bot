package gg.aquatic.bot.release

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReleaseTextTest {
    @Test
    fun `mention syntax in a changelog is made inert`() {
        val text = ReleaseText.changelog("hi @everyone and @here, thanks @someone <@123> <@&456>")

        assertFalse(text.contains("@everyone"))
        assertFalse(text.contains("@here"))
        assertFalse(text.contains("<@123>"))
        assertFalse(text.contains("<@&456>"))
        assertEquals("hi @\u200Beveryone and @\u200Bhere, thanks @\u200Bsomeone <@\u200B123> <@\u200B&456>", text)
    }

    @Test
    fun `control characters go and line breaks stay`() {
        assertEquals("a\nb\tc", ReleaseText.changelog("a\r\nb\tc\u0000\u0007"))
    }

    @Test
    fun `a long changelog is cut to the limit`() {
        val text = ReleaseText.changelog("x".repeat(10_000))

        assertEquals(ReleaseText.MAX_CHANGELOG, text.length)
        assertTrue(text.endsWith("…"))
    }

    @Test
    fun `an empty changelog says so`() {
        assertEquals(ReleaseText.NO_CHANGELOG, ReleaseText.changelog("  \n "))
    }

    @Test
    fun `everyone, user and role mentions in a BuiltByBit message cannot mention`() {
        val text = ReleaseText.bbbChangelog("@everyone <@123> <@&456> [b]@here[/b]")

        assertFalse(text.contains("@everyone"))
        assertEquals("@\u200Beveryone \\<\u200B@\u200B123\\> \\<\u200B@\u200B&456\\> **@\u200Bhere**", text)
    }

    @Test
    fun `a BuiltByBit message cut inside inline code ends the span after an ellipsis`() {
        val text = ReleaseText.bbbChangelog("a".repeat(3_494) + "[icode][a](http://evil.example) <#123>[/icode] tail")

        assertEquals("a".repeat(3_494) + "`[a]\u2026`", text)
    }

    @Test
    fun `a BuiltByBit message over the limit is cut to 3500 with a closed code fence`() {
        val text = ReleaseText.bbbChangelog("[code]" + "x".repeat(10_000) + "[/code]")

        assertTrue(text.length <= ReleaseText.MAX_CHANGELOG)
        assertTrue(text.endsWith("\n```"))
        assertEquals(1, text.split("```").size % 2)
    }

    @Test
    fun `an empty BuiltByBit message says where the changelog is`() {
        assertEquals(ReleaseText.NO_BBB_CHANGELOG, ReleaseText.bbbChangelog("[img]https://x.example/a.png[/img]"))
    }

    @Test
    fun `the title is product and tag, with the release name when it adds something`() {
        assertEquals("Crates v1.2.0", ReleaseText.title("Crates", null, "v1.2.0"))
        assertEquals("Crates v1.2.0", ReleaseText.title("Crates", "Release v1.2.0", "v1.2.0"))
        assertEquals("Crates v1.2.0 - Spring update", ReleaseText.title("Crates", "Spring update", "v1.2.0"))
        assertEquals(ReleaseText.MAX_TITLE, ReleaseText.title("Crates", "n".repeat(900), "v1").length)
    }

    @Test
    fun `a release name equal to the version without its v is not repeated`() {
        assertEquals("Crates v1.2.0", ReleaseText.title("Crates", "1.2.0", "v1.2.0"))
        assertEquals("Crates v1.2.0", ReleaseText.title("Crates", " V1.2.0 ", "v1.2.0"))
        assertEquals("Crates v1.2.0 - 1.2.0 beta", ReleaseText.title("Crates", "1.2.0 beta", "v1.2.0"))
    }
}
