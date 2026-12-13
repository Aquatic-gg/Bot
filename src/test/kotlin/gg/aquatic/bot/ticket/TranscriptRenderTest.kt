package gg.aquatic.bot.ticket

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranscriptRenderTest {
    private val at = Instant.parse("2026-12-13T11:38:15Z")

    private fun line(content: String, author: String = "Ann", urls: List<String> = emptyList()) = TranscriptLine(at, author, content, urls)

    @Test
    fun `a message is one stamped line with continuation lines indented and attachments listed`() {
        val rendered = TranscriptRender.render(
            ThreadHistory(listOf(line("first\nsecond", urls = listOf("https://cdn.example/a.png")), line("", author = "Bob")), truncated = false),
        )

        assertEquals(
            "[2026-12-13 11:38:15 UTC] Ann: first\n    second\n    attachment: https://cdn.example/a.png\n[2026-12-13 11:38:15 UTC] Bob:\n",
            rendered.text,
        )
        assertFalse(rendered.truncated)
    }

    @Test
    fun `a history longer than the limit says so at the top`() {
        val rendered = TranscriptRender.render(ThreadHistory(listOf(line("hi")), truncated = true))

        assertTrue(rendered.text.startsWith("[earlier messages are not part of this transcript]\n"))
        assertTrue(rendered.truncated)
    }

    @Test
    fun `the cap never splits a surrogate pair and the result stays within it`() {
        val emoji = "😀"
        val history = ThreadHistory(listOf(line(emoji.repeat(100))), truncated = false)
        for (cap in 90..140) {
            val rendered = TranscriptRender.render(history, maxBytes = cap)

            assertTrue(rendered.truncated, "cap $cap")
            assertTrue(rendered.text.toByteArray(Charsets.UTF_8).size <= cap, "cap $cap")
            assertEquals(rendered.text, String(rendered.text.toByteArray(Charsets.UTF_8), Charsets.UTF_8), "cap $cap")
            assertTrue(rendered.text.endsWith("[transcript cut at the size limit]\n"), "cap $cap")
        }
    }

    @Test
    fun `a transcript under the cap is kept whole and not marked`() {
        val history = ThreadHistory(List(50) { line("message $it") }, truncated = false)

        val rendered = TranscriptRender.render(history)

        assertFalse(rendered.truncated)
        assertEquals(50, rendered.text.lines().count { it.contains("Ann: message") })
    }

    @Test
    fun `the default cap is two megabytes and holds for a huge history`() {
        val history = ThreadHistory(List(3000) { line("x".repeat(1000)) }, truncated = false)

        val rendered = TranscriptRender.render(history)

        assertTrue(rendered.truncated)
        assertTrue(rendered.text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024)
    }
}
