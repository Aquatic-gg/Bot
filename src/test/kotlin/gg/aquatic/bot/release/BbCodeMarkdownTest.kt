package gg.aquatic.bot.release

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import kotlin.random.Random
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
        assertEquals("\\[a\\]\u200B(https:\u200B//evil.example)", BbCodeMarkdown.convert("[a](https://evil.example)"))
        assertEquals("\\<https:\u200B//evil.example\\>", BbCodeMarkdown.convert("<https://evil.example>"))
    }

    @Test
    fun `a bare url in the text gets no scheme Discord could link`() {
        val out = BbCodeMarkdown.convert("see https://a.example and http://b.example/x")
        assertEquals("see https:\u200B//a.example and http:\u200B//b.example/x", out)
        assertFalse(out.contains("://"))
    }

    @Test
    fun `bare urls over the link cap and unsafe urls in url tags do not link`() {
        val text = (1..11).joinToString(" ") { "[url]https://example.com/$it[/url]" } + " [url]http://plain.example[/url]"
        val out = BbCodeMarkdown.convert(text)
        assertEquals(BbCodeMarkdown.MAX_LINKS, Regex("<https://").findAll(out).count())
        assertEquals(2, Regex(":\u200B//").findAll(out).count())
        assertFalse(Regex("(?<!<)https?://").containsMatchIn(out))
    }

    @Test
    fun `a url written as the label of a link does not link by itself`() {
        assertEquals("[https:\u200B//a.example](https://b.example/x)", BbCodeMarkdown.convert("[url=https://b.example/x]https://a.example[/url]"))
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
        val shown = "[a]\u200B(https:\u200B//evil.example)"
        val fenced = BbCodeMarkdown.convert("``` [code]$link[/code]")
        assertEquals("\\`\\`\\` \n```\n$shown\n```", fenced)
        val inline = BbCodeMarkdown.convert("`x [icode]$link[/icode]")
        assertEquals("\\`x `$shown`", inline)
        val six = BbCodeMarkdown.convert("[code]a``````$link[/code]")
        assertEquals("```\na`\u200B`\u200B`\u200B`\u200B`\u200B`\u200B$shown\n```", six)
    }

    @Test
    fun `a backtick inside inline code cannot end the span before a link`() {
        assertEquals("`x'[a]\u200B(http:\u200B//evil.example)'`", BbCodeMarkdown.convert("[icode]x`[a](http://evil.example)`[/icode]"))
    }

    @Test
    fun `an empty inline code tag leaves no backticks to pair with the next fence`() {
        assertEquals("```\n[a]\u200B(http:\u200B//evil.example)\n```", BbCodeMarkdown.convert("[icode][/icode][code][a](http://evil.example)[/code]"))
    }

    @Test
    fun `a code tag with nothing to show emits nothing, so the next code body stays code`() {
        val next = "[code][a](https://evil.example)[/code]"
        val fenced = "```\n[a]\u200B(https:\u200B//evil.example)\n```"

        assertEquals(fenced, BbCodeMarkdown.convert("[code]\u0001[/code]$next"))
        assertEquals(fenced, BbCodeMarkdown.convert("[icode]\u0001[/icode]$next"))
        assertEquals(fenced, BbCodeMarkdown.convert("[icode]\u200B \t[/icode]$next"))
    }

    @Test
    fun `inline code next to inline code stays two spans`() {
        assertEquals("`a`\u200B`b`", BbCodeMarkdown.convert("[icode]a[/icode][icode]b[/icode]"))
    }

    @Test
    fun `a control character between a scheme and its slashes leaves no link`() {
        assertEquals("see https:\u200B//evil.example", BbCodeMarkdown.convert("see https:\u0001//evil.example"))
        assertEquals("http:\u200B//evil.example", BbCodeMarkdown.convert("http:/\u0085/evil.example"))
        assertEquals("a\nb\tc", BbCodeMarkdown.convert("a\r\nb\tc\u0000\u007F"))
    }

    @Test
    fun `a bracket word whose letter grows in lower case stays text`() {
        assertEquals("\\[\u0130\\]", BbCodeMarkdown.convert("[\u0130]"))
        assertEquals("\\[/\u0130\\]", BbCodeMarkdown.convert("[/\u0130]"))
        assertEquals("Changes for \\[\u0130stanbul\\] servers", BbCodeMarkdown.convert("Changes for [\u0130stanbul] servers"))
        assertEquals("**\u0130zmir**", BbCodeMarkdown.convert("[B]\u0130zmir[/B]"))
    }

    @Test
    fun `a code block inside a quote keeps every line quoted`() {
        assertEquals("> see\n> ```\n> a\n> b\n> ```", BbCodeMarkdown.convert("[quote]see[code]a\nb[/code][/quote]"))
    }

    @Test
    fun `a cut inside code closes the span or the fence after an ellipsis`() {
        assertEquals("`" + "x".repeat(17) + "\u2026`", BbCodeMarkdown.convert("[icode]" + "x".repeat(100) + "[/icode] after", 20))
        assertEquals("```\nxxxx\u2026\n```", BbCodeMarkdown.convert("[code]" + "x".repeat(100) + "[/code] after", 14))
    }

    @Test
    fun `a cut closes the link, the bold and the quote it lands in`() {
        val posted = BbCodeMarkdown.convert("[quote][b][url=https://ok.example/1]" + "x".repeat(100), 40)

        assertEquals("> **[" + "x".repeat(8) + "\u2026](https://ok.example/1)**", posted)
    }

    @ParameterizedTest
    @MethodSource("hostile")
    fun `hostile code and link input posts no link beyond the allowed ones`(raw: String) {
        assertHarmless(raw)
    }

    @Test
    fun `random hostile input posts no link beyond the allowed ones`() {
        val random = Random(FUZZ_SEED)
        repeat(FUZZ_CASES) { case ->
            val filler = if (case % 8 == 0) "x".repeat(random.nextInt(3_300, 3_500)) else ""
            assertHarmless(tokens(random) + filler + tokens(random))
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

    /**
     * What every input has to come out as. In the whole post, whatever Discord takes for code: at most 3500 characters,
     * at most ten links, no control character, and outside the allowed links no `:/`, no `](` and no `@` without its
     * invisible space, so no address, masked link or mention can form. In what Discord renders outside code: no angle
     * bracket and no square bracket but those of the allowed links.
     */
    private fun assertHarmless(raw: String) {
        val posted = ReleaseText.bbbChangelog(raw)
        val rendered = rendered(posted)
        val shown = ALLOWED.replace(rendered, " ")

        assertTrue(posted.length <= ReleaseText.MAX_CHANGELOG, raw)
        assertTrue(ALLOWED.findAll(posted).count() <= BbCodeMarkdown.MAX_LINKS, raw)
        assertFalse(posted.any { it.isISOControl() && it != '\n' && it != '\t' }, raw)
        assertNull(LINK_PART.find(ALLOWED.replace(posted, " ")), raw)
        assertFalse(shown.any { it == '<' || it == ']' }, raw)
        assertEquals(MASKED.findAll(rendered).count(), shown.count { it == '[' }, raw)
    }

    /**
     * The part of a post Discord renders as markdown, by the rules of its parser at each position: a backslash before a
     * character that is no letter, digit or space escapes it; a fence is code when it holds a character other than a line
     * break before the next fence; backticks are inline code up to the same run of backticks that follows a character
     * other than a backtick and is not followed by one. Code and escaped characters are left out; a delimiter without a
     * partner stays text, so what follows it counts as rendered.
     */
    private fun rendered(posted: String): String {
        val text = StringBuilder()
        var at = 0
        while (at < posted.length) {
            val code = if (posted[at] == '`') FENCE.matchAt(posted, at) ?: SPAN.matchAt(posted, at) else null
            when {
                code != null -> at = code.range.last + 1
                posted[at] == '\\' && ESCAPE.matchesAt(posted, at) -> at += 2
                else -> text.append(posted[at++])
            }
        }
        return text.toString()
    }

    private fun tokens(random: Random): String = (1..random.nextInt(1, 30)).joinToString("") { ALPHABET[random.nextInt(ALPHABET.size)] }

    companion object {
        private const val FUZZ_SEED = 65
        private const val FUZZ_CASES = 10_000

        /** The only targets a post may link to: `[url]` tags with a safe https address, which the rows give one host. */
        private val ALLOWED = Regex("""\]\(https://ok\.example/[^\s()<>\[\]]*\)|<https://ok\.example/[^\s()<>\[\]]*>""")
        private val MASKED = Regex("""\]\(https://ok\.example/[^\s()<>\[\]]*\)""")
        private val LINK_PART = Regex(""":/|\]\(|@(?!\u200B)""")
        private val ESCAPE = Regex("""\\[^0-9A-Za-z\s]""")
        private val FENCE = Regex("""```(?:[a-z0-9_+\-.#]+?\n)?\n*[^\n][\s\S]*?\n*```""", RegexOption.IGNORE_CASE)
        private val SPAN = Regex("""(`+)[\s\S]*?[^`]\1(?!`)""")

        /** Pieces of everything the converter reads or writes, and of what Discord would link, to draw random input from. */
        private val ALPHABET = listOf(
            "[b]", "[/b]", "[i]", "[/i]", "[u]", "[/u]", "[s]", "[/s]", "[spoiler]", "[/spoiler]",
            "[url]", "[/url]", "[URL]", "[url=https://ok.example/1]", "[url='https://ok.example/2?a=b&amp;c']", "[url=http://evil.example]",
            "[url=javascript:x]", "[code]", "[/code]", "[CODE]", "[icode]", "[/icode]", "[/ICODE]", "[quote]", "[/quote]", "[list]", "[/list]",
            "[*]", "[heading=2]", "[/heading]", "[img]", "[/img]", "[size=4]", "[/size]",
            "`", "``", "```", "\\", "[", "]", "<", ">", "(", ")", "](", ":", "/", "//", "://", "http", "https://ok.example/3",
            "\n", "\n\n", " ", "\t", "\r", "\r\n", "&amp;", "&lt;", "&gt;", "&", "@", "@everyone", "<@123>", "<#1>", "> ", "# ",
            "*", "**", "_", "__", "~~", "||", "evil.example", "[a](http://evil.example)", "<http://evil.example>", "a", "1", ".", "-",
            "\u0001", "\u0085", "\u007F", "\u0130", "\u200B", "\uE000", "\uD83D", "\uD83D\uDE00",
        )

        @JvmStatic
        fun hostile(): List<String> = listOf(
            "see https:\u0001//evil.example",
            "http:/\u0085/evil.example",
            "https:\u0001//evil.example ".repeat(12),
            "[code]\u0001[/code][code][a](https://evil.example)[/code]",
            "[icode]\u0001[/icode][icode]b[/icode][code][a](https://evil.example)[/code]",
            "[code]\u0085[/code][code][x](https:evil.example) <#123> # head[/code]",
            "[icode]\u0001[/icode][icode][x](https:evil.example) <#123>[/icode]",
            "Changes for [\u0130stanbul] servers [/\u0130]",
            "a".repeat(3_300) + "[icode]" + "<#123> [x](https:evil.example) ".repeat(40) + "[/icode]",
            "[code]" + "<#123> [x](https:evil.example)\n".repeat(200) + "[/code]",
            "[b][url=https://ok.example/1]" + "<#123> [x](https:evil.example) ".repeat(200),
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
