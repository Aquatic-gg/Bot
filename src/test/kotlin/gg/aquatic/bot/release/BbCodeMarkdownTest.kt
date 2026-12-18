package gg.aquatic.bot.release

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BbCodeMarkdownTest {
    @Test
    fun `bold, list and quote are converted`() {
        assertEquals("**New** and *old*", BbCodeMarkdown.convert("[b]New[/b] and [i]old[/i]"))
        assertEquals("Changes:\n- Crates\n- Menus", BbCodeMarkdown.convert("Changes:[list][*]Crates\n[*]Menus[/list]"))
        assertEquals("> said", BbCodeMarkdown.convert("[quote]said[/quote]"))
    }

    @Test
    fun `code is fenced and inline code is quoted`() {
        assertEquals("```\n[b]x[/b]\n```", BbCodeMarkdown.convert("[code][b]x[/b][/code]"))
        assertEquals("use `/give`", BbCodeMarkdown.convert("use [icode]/give[/icode]"))
    }

    @Test
    fun `an https link becomes a masked link`() {
        assertEquals("[docs](https://example.com/a?b=1&c=2)", BbCodeMarkdown.convert("[url=https://example.com/a?b=1&amp;c=2]docs[/url]"))
        assertEquals("<https://example.com/x>", BbCodeMarkdown.convert("[url]https://example.com/x[/url]"))
    }

    @Test
    fun `a javascript or http url stays text`() {
        assertEquals("hi", BbCodeMarkdown.convert("[url=javascript:alert(1)]hi[/url]"))
        assertEquals("hi", BbCodeMarkdown.convert("[url=http://example.com]hi[/url]"))
        assertEquals("hi", BbCodeMarkdown.convert("[url=https://e.com/a)b]hi[/url]"))
    }

    @Test
    fun `the eleventh link stays text`() {
        val text = (1..11).joinToString(" ") { "[url=https://example.com/$it]l$it[/url]" }
        val out = BbCodeMarkdown.convert(text)
        assertEquals(BbCodeMarkdown.MAX_LINKS, Regex("\\]\\(https").findAll(out).count())
        assertTrue(out.endsWith(" l11"))
    }

    @Test
    fun `a raw markdown link in plain text does not render`() {
        assertEquals("\\[a\\](https:/\u200B/evil.example)", BbCodeMarkdown.convert("[a](https://evil.example)"))
        assertEquals("\\<https:/\u200B/evil.example\\>", BbCodeMarkdown.convert("<https://evil.example>"))
    }

    @Test
    fun `a bare url in the text gets no scheme Discord could link`() {
        val out = BbCodeMarkdown.convert("see https://a.example and http://b.example/x")
        assertEquals("see https:/\u200B/a.example and http:/\u200B/b.example/x", out)
        assertFalse(out.contains("://"))
    }

    @Test
    fun `bare urls over the link cap and unsafe urls in url tags do not link`() {
        val text = (1..11).joinToString(" ") { "[url]https://example.com/$it[/url]" } + " [url]http://plain.example[/url]"
        val out = BbCodeMarkdown.convert(text)
        assertEquals(BbCodeMarkdown.MAX_LINKS, Regex("<https://").findAll(out).count())
        assertEquals(2, Regex(":/\u200B/").findAll(out).count())
        assertFalse(Regex("(?<!<)https?://").containsMatchIn(out))
    }

    @Test
    fun `a url written as the label of a link does not link by itself`() {
        assertEquals("[https:/\u200B/a.example](https://b.example/x)", BbCodeMarkdown.convert("[url=https://b.example/x]https://a.example[/url]"))
    }

    @Test
    fun `images are dropped and layout tags keep their text`() {
        assertEquals("a  b", BbCodeMarkdown.convert("a [img]https://x.example/i.png[/img] b"))
        assertEquals("big red", BbCodeMarkdown.convert("[size=5][color=red]big red[/color][/size]"))
    }

    @Test
    fun `entities are decoded and a bracket word stays text`() {
        assertEquals("a & b \"c\"", BbCodeMarkdown.convert("a &amp; b &quot;c&quot;"))
        assertEquals("\\[Fixed\\] bug", BbCodeMarkdown.convert("[Fixed] bug"))
    }

    @Test
    fun `backticks in the text cannot close or open a code span around a code body`() {
        val link = "[a](https://evil.example)"
        val fenced = BbCodeMarkdown.convert("``` [code]$link[/code]")
        assertEquals("\\`\\`\\` \n```\n$link\n```", fenced)
        val inline = BbCodeMarkdown.convert("`x [icode]$link[/icode]")
        assertEquals("\\`x `$link`", inline)
        val six = BbCodeMarkdown.convert("[code]a``````$link[/code]")
        assertEquals("```\na`\u200B`\u200B`\u200B`\u200B`\u200B`\u200B$link\n```", six)
    }

    @Test
    fun `a scheme split by an empty tag does not link`() {
        for (raw in listOf("https:[/b]//evil.example", "https:[b][/b]//evil.example", "https:[size=1][/size]//evil.example", "https:[img][/img]//evil.example")) {
            assertFalse(BbCodeMarkdown.convert(raw).contains("://"), raw)
        }
    }

    @Test
    fun `many code tags inside a dropped tag convert in linear time`() {
        val raw = "[img]" + "[code]".repeat(10_900)
        val withClosers = "[img]" + "[code]x".repeat(5_000) + "[/code]"
        assertTimeoutPreemptively(Duration.ofSeconds(1)) {
            BbCodeMarkdown.convert(raw)
            BbCodeMarkdown.convert(withClosers.repeat(2))
        }
    }

    @Test
    fun `an unclosed tag and 10k nested tags convert in linear time`() {
        val nested = "[b]".repeat(10_000) + "x" + "[quote]".repeat(10_000) + "[code]" + "[url=https://a.example]".repeat(5_000)
        val raw = "[".repeat(20_000) + "[url]".repeat(10_000) + "[code]".repeat(5_000) + "[icode]".repeat(5_000)
        assertTimeoutPreemptively(Duration.ofSeconds(1)) {
            assertFalse(BbCodeMarkdown.convert(nested).isEmpty())
            BbCodeMarkdown.convert(raw)
        }
    }
}
