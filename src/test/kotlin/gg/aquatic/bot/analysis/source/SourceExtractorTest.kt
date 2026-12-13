package gg.aquatic.bot.analysis.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SourceExtractorTest {
    private fun file(name: String, url: String = "https://cdn.discordapp.com/a/$name") = TextSource.Attachment(name, 10, url)

    @Test
    fun `attachments come before links and only log or text files count`() {
        val log = file("latest.log")
        val notes = file("NOTES.TXT")

        val sources = SourceExtractor.from(
            "see https://mclo.gs/Ab12 please",
            listOf(file("screenshot.png"), log, file("plugin.jar"), notes),
        )

        assertEquals(listOf(log, notes, TextSource.Mclogs("Ab12")), sources)
    }

    @Test
    fun `a link in angle brackets or at the end of a sentence is found, a lookalike is not`() {
        val sources = SourceExtractor.from("<https://mclo.gs/Ab12>, and https://mclo.gs/Cd34. not https://mclo.gs.evil.tld/Ef56", emptyList())

        assertEquals(listOf(TextSource.Mclogs("Ab12"), TextSource.Mclogs("Cd34")), sources)
    }

    @Test
    fun `chat is not a log, a stack frame or three log lines are`() {
        assertTrue(SourceExtractor.from("my server crashes, at 5 pm (again) help", emptyList()).isEmpty())
        assertTrue(SourceExtractor.from("[12:00:01 INFO]: one\n[12:00:02 INFO]: two", emptyList()).isEmpty())

        val frame = "crash:\n\tat org.bukkit.Foo.bar(Foo.java:10)"
        assertEquals(listOf(TextSource.Pasted(frame)), SourceExtractor.from(frame, emptyList()))

        val lines = "[12:00:01 INFO]: one\n[12:00:02 WARN]: two\n[12:00:03 ERROR]: three"
        assertEquals(listOf(TextSource.Pasted(lines)), SourceExtractor.from(lines, emptyList()))
    }

    @Test
    fun `the same link or file twice is one source`() {
        val log = file("latest.log")

        val sources = SourceExtractor.from("https://mclo.gs/Ab12 https://www.mclo.gs/Ab12", listOf(log, log))

        assertEquals(listOf(log, TextSource.Mclogs("Ab12")), sources)
    }

    @Test
    fun `at most three sources are taken`() {
        val files = (1..5).map { file("$it.log") }

        assertEquals(files.take(3), SourceExtractor.from("https://mclo.gs/Ab12", files))
    }
}
