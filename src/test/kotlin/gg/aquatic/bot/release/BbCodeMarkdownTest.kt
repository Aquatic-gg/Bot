package gg.aquatic.bot.release

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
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
        assertEquals("[docs](<https://example.com/a?b=1&c=2>)", BbCodeMarkdown.convert("[url=https://example.com/a?b=1&amp;c=2]docs[/url]"))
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
        assertEquals(BbCodeMarkdown.MAX_LINKS, Regex("\\]\\(<https").findAll(out).count())
        assertTrue(out.endsWith(" l11"))
    }

    @Test
    fun `a raw markdown link in plain text does not render`() {
        assertEquals("\\[a\\]\u200B(https:\u200B//evil.example)", BbCodeMarkdown.convert("[a](https://evil.example)"))
        assertEquals("\\<\u200Bhttps:\u200B//evil.example\\>", BbCodeMarkdown.convert("<https://evil.example>"))
    }

    @Test
    fun `emphasis and spoiler characters of the text are escaped`() {
        assertEquals("2 \\* 3 \\*\\*x\\*\\* snake\\_case \\~\\~y\\~\\~ \\|\\|z\\|\\|", BbCodeMarkdown.convert("2 * 3 **x** snake_case ~~y~~ ||z||"))
    }

    @Test
    fun `a link address is written without the characters markdown pairs or starts an address with`() {
        assertEquals(
            "[l](<https://ok.example/%2A%2Ahttp%3A//evil.example>)",
            BbCodeMarkdown.convert("[url=https://ok.example/**http://evil.example]l[/url]"),
        )
        assertEquals("<https://ok.example/a%5Fb%7Ec%27d>", BbCodeMarkdown.convert("[url]https://ok.example/a_b~c'd[/url]"))
        assertEquals("[l](<https://ok.example/%C3%A9?q=%F0%9F%98%80>)", BbCodeMarkdown.convert("[url=https://ok.example/\u00E9?q=\uD83D\uDE00]l[/url]"))
    }

    @Test
    fun `an emphasis opener before a link finds no partner inside its address`() {
        assertEquals(
            "\\*\\*[l](<https://ok.example/%2A%2A%5F%5Fhttp%3A//a.example/%5F%5F%7E%7Ehttp%3A//b.example/%7E%7E>)",
            BbCodeMarkdown.convert("**[url=https://ok.example/**__http://a.example/__~~http://b.example/~~]l[/url]"),
        )
        assertEquals("**<https://ok.example/%2A%2Ax>**", BbCodeMarkdown.convert("[b][url]https://ok.example/**x[/url][/b]"))
    }

    @Test
    fun `a link address without a path gets the slash that ends its host`() {
        assertEquals("[docs](<https://example.com/>)", BbCodeMarkdown.convert("[url=https://example.com]docs[/url]"))
        assertEquals("<https://example.com/?a=1>", BbCodeMarkdown.convert("[url]https://example.com?a=1[/url]"))
    }

    @Test
    fun `an unpaired masked link ends at its angle bracket and the text after it stays out of the address`() {
        val posted = BbCodeMarkdown.convert("[B]Read the [URL=https://ok.example/wiki][B]wiki[/B][/URL]![/B]")

        assertEquals("**Read the [wiki](<https://ok.example/wiki>)!**", posted)
    }

    @Test
    fun `a heading holding bold writes its delimiter once`() {
        assertEquals("**Changes in 1.2.0**", BbCodeMarkdown.convert("[HEADING=2]Changes in [B]1.2.0[/B][/HEADING]"))
    }

    @Test
    fun `an emphasis kind already open writes no second delimiter`() {
        assertEquals("**a b c**", BbCodeMarkdown.convert("[b]a [b]b[/b] c[/b]"))
        assertEquals("*a b*", BbCodeMarkdown.convert("[i]a [i]b[/i][/i]"))
    }

    @Test
    fun `bold and italic after a list bullet pair on their own`() {
        assertEquals("- **Fixed**\u200B*\u200B crash*", BbCodeMarkdown.convert("[*][B]Fixed[/B][I] crash[/I]"))
        assertEquals("**a**\u200B**b**", BbCodeMarkdown.convert("[B]a[/B][B]b[/B]"))
        assertEquals("__a__\u200B__b__", BbCodeMarkdown.convert("[U]a[/U][U]b[/U]"))
        assertEquals("__a__*b*", BbCodeMarkdown.convert("[U]a[/U][I]b[/I]"))
        assertEquals("*a*\u200B**b**", BbCodeMarkdown.convert("[I]a[/I][B]b[/B]"))
    }

    @Test
    fun `whitespace inside a delimiter is parted from it by an invisible space`() {
        assertEquals("*Note: \u200B*x", BbCodeMarkdown.convert("[I]Note: [/I]x"))
        assertEquals("**\u200B a**", BbCodeMarkdown.convert("[b] a[/b]"))
        assertEquals("**\u200B\nbody**", BbCodeMarkdown.convert("[b]\nbody[/b]"))
    }

    @Test
    fun `an emphasis tag with nothing in it writes nothing`() {
        assertEquals("a  b", BbCodeMarkdown.convert("a [B][/B] b"))
        assertEquals("a  b", BbCodeMarkdown.convert("a [b][i][/i][/b] b"))
        assertEquals("x", BbCodeMarkdown.convert("[spoiler][/spoiler]x[heading][/heading]"))
    }

    @Test
    fun `an empty emphasis takes back only its own delimiter and the invisible space before it`() {
        assertEquals("**a**xy", BbCodeMarkdown.convert("[B]a[/B][B][/B]x[I][/I]y"))
        assertEquals("**https:**//evil.example", BbCodeMarkdown.convert("[B]https:[/B][B][/B]/[I][/I]/evil.example"))
        assertEquals("**a**c", BbCodeMarkdown.convert("[B]a[/B][I][B][/B][/I]c"))
        assertEquals("**a**c", BbCodeMarkdown.convert("[B]a[/B][B][I][/I][/B]c"))
    }

    @Test
    fun `whitespace after an emptied emphasis is still parted from the delimiter before it`() {
        assertEquals("**\u200B x**", BbCodeMarkdown.convert("[B][I][/I] x[/B]"))
    }

    @Test
    fun `a stripped tag after an emphasis opener keeps the whitespace parted from the delimiter`() {
        for (tag in listOf("[COLOR=red]" to "[/COLOR]", "[SIZE=4]" to "[/SIZE]", "[FONT=Arial]" to "[/FONT]", "[ALIGN=center]" to "[/ALIGN]")) {
            assertEquals("*\u200B note*", BbCodeMarkdown.convert("[I]${tag.first} note${tag.second}[/I]"), tag.first)
        }
        assertEquals("*~~\u200B note~~*", BbCodeMarkdown.convert("[I][S] note[/S][/I]"))
    }

    @Test
    fun `no-break spaces and the byte order mark count as whitespace next to a delimiter`() {
        assertEquals("*\u200B\u00A0note*", BbCodeMarkdown.convert("[I]\u00A0note[/I]"))
        assertEquals("*\u200B\u2007note*", BbCodeMarkdown.convert("[I]\u2007note[/I]"))
        assertEquals("*\u200B\u202Fnote*", BbCodeMarkdown.convert("[I]\u202Fnote[/I]"))
        assertEquals("*\u200B\uFEFFnote*", BbCodeMarkdown.convert("[I]\uFEFFnote[/I]"))
        assertEquals("*x\u00A0\u200B*", BbCodeMarkdown.convert("[I]x\u00A0[/I]"))
        assertEquals("*x\uFEFF\u200B*", BbCodeMarkdown.convert("[I]x\uFEFF[/I]"))
    }

    @Test
    fun `random emphasis tags keep every character of the text`() {
        val random = Random(FUZZ_SEED)
        repeat(FUZZ_CASES) {
            val raw = (1..random.nextInt(1, 30)).joinToString("") { EMPHASIS_ALPHABET[random.nextInt(EMPHASIS_ALPHABET.size)] }
            val text = raw.replace(Regex("""\[/?[a-z]+]"""), "")

            assertEquals(text, BbCodeMarkdown.convert(raw).replace(Regex("""[\u200B*_~|]"""), ""), raw)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://ok.example:8443/x", "https://user@ok.example/x", "https://ok_.example/x", "https://*.example/x", "https://ok.example~x/",
            "https:///ok.example", "https://.ok.example/", "HTTPS://ok.example/x", "https://ok.example/a b", "https://ok.example/a\\b",
            "https://ok.example/a|b", "https://ok.example/a\"b", "https://ok.example/a`b", "https://ok.example/<b>",
        ],
    )
    fun `an address whose host is no plain name or that holds a refused character stays text`(address: String) {
        assertEquals("l", BbCodeMarkdown.convert("[url=$address]l[/url]"))
    }

    @Test
    fun `an address that passes 300 characters once encoded stays text`() {
        val fits = "https://ok.example/ab" + "_".repeat(93)
        val grows = "https://ok.example/abc" + "_".repeat(93)

        assertEquals("[l](<https://ok.example/ab" + "%5F".repeat(93) + ">)", BbCodeMarkdown.convert("[url=$fits]l[/url]"))
        assertEquals("l", BbCodeMarkdown.convert("[url=$grows]l[/url]"))
    }

    @Test
    fun `mention, timestamp and command forms inside code get an invisible space after the angle bracket`() {
        assertEquals("`<\u200B#123> <\u200Bt:1700000000:R>`", BbCodeMarkdown.convert("[icode]<#123> <t:1700000000:R>[/icode]"))
        assertEquals("```\n<\u200B/ban:123> <\u200B@\u200B&456> <\u200B:e:1>\n```", BbCodeMarkdown.convert("[code]</ban:123> <@&456> <:e:1>[/code]"))
    }

    @Test
    fun `a link is not written while an angle bracket of the input is open before it`() {
        assertEquals("`<\u200Bx`l\\>", BbCodeMarkdown.convert("[icode]<x[/icode][url=https://ok.example/1]l[/url]&gt;"))
        assertEquals("`<\u200Bx`https:\u200B//ok.example/1", BbCodeMarkdown.convert("[icode]<x[/icode][url]https://ok.example/1[/url]"))
        assertEquals("`<\u200Bx` [l](<https://ok.example/1>)", BbCodeMarkdown.convert("[icode]<x[/icode] [url=https://ok.example/1]l[/url]"))
        assertEquals("`<\u200Bx>`[l](<https://ok.example/1>)", BbCodeMarkdown.convert("[icode]<x>[/icode][url=https://ok.example/1]l[/url]"))
    }

    @Test
    fun `a link whose label leaves an angle bracket open ends as text in brackets`() {
        assertEquals("[`<\u200Bb`]\\>", BbCodeMarkdown.convert("[url=https://ok.example/1][icode]<b[/icode][/url]&gt;"))
        assertEquals("[a\\<\u200B3]", BbCodeMarkdown.convert("[url=https://ok.example/1]a<3[/url]"))
        assertEquals("[a \\<\u200B3 you](<https://ok.example/1>)", BbCodeMarkdown.convert("[url=https://ok.example/1]a <3 you[/url]"))
    }

    @Test
    fun `an emphasis opener that pairs inside inline code exposes no mention form`() {
        assertEquals("\\*\\*`a** <\u200B#123> `", BbCodeMarkdown.convert("**[icode]a** <#123> [/icode]"))
        assertEquals("**`a** <\u200B#123>`**", BbCodeMarkdown.convert("[b][icode]a** <#123>[/icode][/b]"))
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
        assertEquals("[https:\u200B//a.example](<https://b.example/x>)", BbCodeMarkdown.convert("[url=https://b.example/x]https://a.example[/url]"))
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

        assertEquals("> **[" + "x".repeat(5) + "\u2026](<https://ok.example/1>)**", posted)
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
     * What every input has to come out as, read from the characters of the post alone, with no guess at which delimiters
     * Discord pairs or what it takes for code: at most 3500 characters and at most ten links, each to the one host the
     * rows may link, with an address of letters, digits and `-./?#=&%+,;!$` only. Everywhere else no control character,
     * no `:/`, no `](`, and no `@` or `<` without its invisible space, so no address, masked link or mention can form
     * there whatever the text around it does. And no `<` of the input reaches the `:/` of a link without a space or a
     * `>` between them, which Discord would take for an address in angle brackets.
     */
    private fun assertHarmless(raw: String) {
        val posted = ReleaseText.bbbChangelog(raw)

        assertTrue(posted.length <= ReleaseText.MAX_CHANGELOG, raw)
        assertTrue(ALLOWED.findAll(posted).count() <= BbCodeMarkdown.MAX_LINKS, raw)
        assertNull(UNSAFE.find(ALLOWED.replace(posted, " "))?.let { "${it.value} at ${it.range.first}" }, raw)
        assertNull(SPANNED.find(posted)?.value, raw)
    }

    private fun tokens(random: Random): String = (1..random.nextInt(1, 30)).joinToString("") { ALPHABET[random.nextInt(ALPHABET.size)] }

    companion object {
        private const val FUZZ_SEED = 65
        private const val FUZZ_CASES = 10_000
        private const val TARGET = """https://ok\.example/[0-9A-Za-z\-./?#=&%+,;!$]*"""

        /** The only links a post may hold: those of `[url]` tags with a safe https address, which the rows give one host. */
        private val ALLOWED = Regex("""\]\(<$TARGET>\)|<$TARGET>""")
        private val UNSAFE = Regex(""":/|\]\(|[@<](?!\u200B)|[\p{Cc}&&[^\n\t]]""")
        private val SPANNED = Regex("""<\u200B[^ >]*:/""")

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
            "[url=https://ok.example/**http://evil.example]", "[url=https://ok.example/a_b~c/__http://evil.example/__]", "[url=https://ok.example]",
            "[url=https://ok.example:1/x]", "[url=https://evil_.example/x]", "[url=https://ok.example/x@evil.example]", "~", "|", "%", "?", "#", "'",
            "<t:1700000000:R>", "</ban:123>", "<:e:1>", "<a:e:1>", "<@&1>", "<@!1>", "<id:browse>", "&lt;#1&gt;", "&lt;@1&gt;", "- ", "-# ",
        )

        /** Emphasis tags and characters no markdown escapes, so the text of a post is the text of its input. */
        private val EMPHASIS_ALPHABET = listOf(
            "[b]", "[/b]", "[i]", "[/i]", "[u]", "[/u]", "[s]", "[/s]", "[spoiler]", "[/spoiler]", "a", "x", ":", "/", ".",
        )

        @JvmStatic
        fun hostile(): List<String> = listOf(
            "**[icode]a** <#123> [/icode]",
            "[b][icode]a** <#123>[/icode][/b]",
            "**a\n[code]b** <#123>\nc[/code]",
            "[i][icode]a* <t:1700000000:R> [/icode][/i]",
            "__[icode]a__ </ban:123> [/icode]",
            "||[icode]a|| <#123> [/icode]",
            "- a\n[code]- b <#123>[/code]",
            "[icode]<:e:1> <a:e:1> <id:browse> <@!1> &lt;#1&gt;[/icode] &lt;#1&gt; &lt;@&amp;1&gt;",
            "**[url=https://ok.example/**http://evil.example]label[/url]",
            "[b][url=https://ok.example/**http://evil.example]label[/url][/b]",
            "**[url]https://ok.example/**http://evil.example[/url]",
            "||[url=https://ok.example/||http://evil.example]label[/url]",
            "[s][url=https://ok.example/~~http://evil.example]label[/url][/s]",
            "**[url=https://ok.example/**__http://a.example/__~~http://b.example/~~__http://c.example/__~~http://d.example/~~]label[/url]",
            "_[url=https://ok.example/a_/http://evil.example]l[/url]",
            "**[url]https://ok.example/**__http://a.example/__~~http://b.example/~~[/url]",
            "see [b]this[/b] **[url=https://ok.example/x**]l[/url] and more ** text",
            "[b]x[url=https://ok.example][icode]**[/icode][/url].evil.example/login[/b]",
            "[url=https://ok.example/x:y@evil.example]l[/url] [url]https://ok.example/x://evil.example[/url]",
            "[b]y[icode]**<x[/icode][url=https://ok.example/1]l[/url]&gt;",
            "[code]<x[/code][url]https://ok.example/1[/url]&gt; &lt;[url=https://ok.example/1]l[/url]>",
            "a".repeat(3_494) + "[icode][a](http://evil.example) <#123>[/icode]",
            "a".repeat(3_493) + "[code][a](http://evil.example) <#123>[/code]",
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
