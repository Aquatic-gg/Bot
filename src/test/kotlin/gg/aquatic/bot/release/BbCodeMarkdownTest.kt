package gg.aquatic.bot.release

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
        val shown = "[a](https:/\u200B/evil.example)"
        val fenced = BbCodeMarkdown.convert("``` [code]$link[/code]")
        assertEquals("\\`\\`\\` \n```\n$shown\n```", fenced)
        val inline = BbCodeMarkdown.convert("`x [icode]$link[/icode]")
        assertEquals("\\`x `$shown`", inline)
        val six = BbCodeMarkdown.convert("[code]a``````$link[/code]")
        assertEquals("```\na`\u200B`\u200B`\u200B`\u200B`\u200B`\u200B$shown\n```", six)
    }

    @Test
    fun `a backtick inside inline code cannot end the span before a link`() {
        assertEquals("`x'[a](http:/\u200B/evil.example)'`", BbCodeMarkdown.convert("[icode]x`[a](http://evil.example)`[/icode]"))
    }

    @Test
    fun `an empty inline code tag leaves no backticks to pair with the next fence`() {
        assertEquals("```\n[a](http:/\u200B/evil.example)\n```", BbCodeMarkdown.convert("[icode][/icode][code][a](http://evil.example)[/code]"))
    }

    @Test
    fun `a code block inside a quote keeps every line quoted`() {
        assertEquals("> see\n> ```\n> a\n> b\n> ```", BbCodeMarkdown.convert("[quote]see[code]a\nb[/code][/quote]"))
    }

    @ParameterizedTest
    @MethodSource("hostile")
    fun `hostile code and link input posts no link beyond the allowed ones`(raw: String) {
        val posted = ReleaseText.bbbChangelog(raw)
        val allowed = ALLOWED.findAll(posted).count()

        assertEquals(allowed, Regex("://").findAll(posted).count(), posted)
        assertTrue(allowed <= BbCodeMarkdown.MAX_LINKS, posted)
        assertNull(LIVE_LINK.find(ALLOWED.replace(rendered(posted), "")), posted)
        assertTrue(posted.length <= ReleaseText.MAX_CHANGELOG, posted)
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

    /**
     * The part of a post Discord renders as markdown, by its rules: a fence or inline code span is cut out, an escaped
     * character is dropped, a delimiter without a partner stays text (so what follows it counts as rendered).
     */
    private fun rendered(posted: String): String {
        val text = StringBuilder()
        var i = 0
        while (i < posted.length) {
            val delimiter = if (posted.startsWith("```", i)) "```" else "`"
            when {
                posted[i] == '\\' -> i += 2
                posted[i] == '`' -> {
                    val end = posted.indexOf(delimiter, i + delimiter.length)
                    if (end < 0) text.append(delimiter)
                    i = if (end < 0) i + delimiter.length else end + delimiter.length
                }
                else -> text.append(posted[i++])
            }
        }
        return text.toString()
    }

    companion object {
        /** The only targets the hostile rows may link to: `[url]` tags with a safe https address. */
        private val ALLOWED = Regex("""\]\(https://ok\.example/\d+\)|<https://ok\.example/\d+>""")
        private val LIVE_LINK = Regex("""\]\(\s*<?\s*https?:|<\s*https?:|://""", RegexOption.IGNORE_CASE)

        @JvmStatic
        fun hostile(): List<String> = listOf(
            "[icode]x`[a](http://evil.example)`[/icode]",
            "[icode][/icode][code][a](http://evil.example)[/code]",
            "[icode] [/icode][code]\n\n[/code]`[a](https://evil.example)`",
            "`[icode]a[/icode]`[a](https://evil.example)`",
            "[icode]a``[/icode][url=https://ok.example/1]ok[/url]``<https://evil.example>``",
            "[icode]a[/icode][icode]b[/icode]``[a](https://evil.example)``",
            "[icode]a[code]b[/icode][a](https://evil.example)[/code]",
            "[code]a[icode]b[/code]`[a](https://evil.example)`[/icode]",
            "```[code]x```[a](https://evil.example)```[/code]```",
            "[code]``[/code][a](https://evil.example)[code]``[/code]",
            "[icode]unclosed `[a](https://evil.example)` [code]also unclosed",
            "[quote][code]x\n[a](https://evil.example)\n<https://evil.example>[/code]after[/quote]",
            "[url=https://ok.example/1][icode]https://evil.example[/icode][/url]",
            "[url][icode]https://ok.example/1[/icode][/url]",
            "[url=https://ok.example/1][code][a](https://evil.example)[/code][/url]",
            "\uE000[url=https://ok.example/1]ok[/url] https\uE000evil.example [icode]https\uE000//evil.example[/icode]",
            "[icode]&lt;https://evil.example&gt;[/icode] &lt;https://evil.example&gt;",
            "https:[/b]//evil.example",
            "https:[b][/b]//evil.example",
            "https:[size=1][/size]//evil.example",
            "https:[img][/img]//evil.example",
            (1..12).joinToString("") { "[url=https://ok.example/$it]$it[/url][icode]`[/icode]" } + "[url]https://evil.example[/url]",
            "[icode]`[/icode]https://evil.example [code][a](https://evil.example)[/code]".repeat(200),
        )
    }
}
