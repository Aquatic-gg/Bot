package gg.aquatic.bot.release

import java.util.Locale

/**
 * Converts the BBCode of a BuiltByBit update, which any account that can edit the resource controls, to Discord markdown
 * of a bounded length. Control characters leave the input before anything is decided on it, and every character reaches
 * the output through [Output], the one place that decides what Discord may read as markup; nothing rewrites the output
 * afterwards. One forward pass with a bounded stack of open tags, so the time is linear in the input and nesting is capped.
 *
 * What is posted is safe whichever delimiters Discord pairs, because nothing in it depends on the pairing. Everything
 * somebody else wrote, in text and in code alike, gets an invisible space between `:` and `/`, between `]` and `(`, after
 * `@` and after `<`, so no address, masked link or mention forms from it, as code or as text. The only addresses without
 * that space are the targets of at most [MAX_LINKS] links, each rebuilt by [linkTarget] from ASCII letters, digits and
 * characters that pair with nothing and start no second address, written in angle brackets (`[label](<target>)`) so that
 * the address ends at its `>` whatever follows, and none is written while a `<` of the input could still take it in. On
 * top of that the text has its brackets, backslashes, backticks and emphasis characters escaped, a code tag or an emphasis
 * tag that would show nothing emits nothing, an emphasis kind already open writes no second delimiter, a delimiter is
 * parted by a gap from the whitespace next to it, inline code holds no backtick (it becomes `'`) and keeps apart from
 * the span before it, and a cut closes what is open, so the post also reads as it was written.
 */
internal object BbCodeMarkdown {
    const val MAX_LINKS = 10
    const val MAX_OUTPUT = 128 * 1024
    private const val MAX_DEPTH = 32
    private const val MAX_TAG = 300
    private const val MAX_URL = 300
    private const val FENCE = "```"
    private const val URL_END = "[/url]"
    private const val GAP = '\u200B'
    private const val ELLIPSIS = '\u2026'

    /** The widest piece of a code body, where nothing is escaped: a surrogate pair, or a character with its gap. */
    private const val PIECE = 2
    private const val ESCAPED = "[]<>\\`*_~|"

    /** What Discord's `\s` takes for whitespace: the Java and Kotlin kinds, the no-break spaces and the byte order mark. */
    private fun isSpace(point: Int): Boolean =
        Character.isWhitespace(point) || Character.isSpaceChar(point) || point == 0xFEFF
    private const val HTTPS = "https://"

    /** What an address holds as it is after its host; [URL_REFUSED] refuses the link and the rest is percent-encoded. */
    private const val URL_PLAIN = "-./?#=&%+,;!$"
    private const val URL_REFUSED = "()<>[]\\@\"|`"
    private const val HEX = "0123456789ABCDEF"
    private const val DELETE = 0x7F
    private val DROPPED = setOf("img", "media", "attach", "video")
    private val STRIPPED = setOf(
        "size", "color", "font", "align", "center", "left", "right", "indent", "table", "tr", "td", "th", "highlight", "hr", "php", "html",
    )
    private val STRUCTURE = setOf("url", "code", "icode", "*")

    /** What a formatting tag opens with and what closes it. */
    private val MARKUP = mapOf(
        "b" to ("**" to "**"), "i" to ("*" to "*"), "u" to ("__" to "__"), "s" to ("~~" to "~~"), "spoiler" to ("||" to "||"),
        "heading" to ("**" to "**\n"), "list" to ("" to "\n"), "quote" to ("> " to "\n"),
    )
    private val EMPHASIS = setOf("b", "i", "u", "s", "spoiler", "heading")
    private val OWN_LINE = setOf("heading", "list", "quote")
    private val ENTITIES = listOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'")

    /**
     * [from] and [at] are where the output stood before and after what an emphasis tag wrote (its delimiter and the gap
     * before it), or -1 for any other tag; [afterDelimiter] is what the output held of it at [from].
     */
    private class Open(val name: String, val close: String, val from: Int = -1, val at: Int = -1, val afterDelimiter: Boolean = false)

    private class Tag(val name: String, val arg: String?, val closing: Boolean)

    /** The markdown of [raw] in at most [max] characters; a longer one ends in an ellipsis with everything open closed. */
    fun convert(raw: String, max: Int = MAX_OUTPUT): String {
        val text = readable(raw)
        val out = Output(max)
        val stack = ArrayList<Open>()
        var links = 0
        var quotes = 0
        var dropping = 0
        var codeUnclosed = false
        var inlineUnclosed = false
        var i = 0

        fun close(entry: Open) {
            when (entry.name) {
                "quote" -> {
                    quotes--
                    out.endQuote()
                }
                in DROPPED -> dropping--
                "url" -> if (entry.close.isNotEmpty()) out.endLink(entry.close)
                else -> if (entry.at >= 0) out.closeEmphasis(MARKUP.getValue(entry.name).second, entry) else out.close(entry.close)
            }
        }

        while (i < text.length && !out.full) {
            val end = if (text[i] == '[') tagEnd(text, i) else -1
            val tag = if (end > 0) tag(text, i, end) else null
            if (tag == null) {
                i = if (dropping == 0) plain(text, i, out, quotes > 0) else i + 1
                continue
            }
            i = end + 1
            when {
                tag.closing -> {
                    val index = stack.indexOfLast { it.name == tag.name }
                    if (index >= 0) {
                        while (stack.size > index) close(stack.removeAt(stack.size - 1))
                    }
                }
                tag.name == "*" -> if (dropping == 0) {
                    out.lineStart(quotes > 0)
                    out.markup("- ")
                }
                tag.name == "code" || tag.name == "icode" -> {
                    val block = tag.name == "code"
                    val closer = "[/${tag.name}]"
                    val unclosed = if (block) codeUnclosed else inlineUnclosed
                    val stop = if (unclosed) -1 else text.indexOf(closer, i, ignoreCase = true)
                    if (stop < 0) {
                        if (block) codeUnclosed = true else inlineUnclosed = true
                    } else {
                        if (dropping == 0) {
                            if (block) out.fence(text, i, stop, quotes > 0) else out.span(text, i, stop)
                        }
                        i = stop + closer.length
                    }
                }
                tag.name in DROPPED -> if (stack.size < MAX_DEPTH) {
                    stack += Open(tag.name, "")
                    dropping++
                }
                dropping > 0 || stack.size >= MAX_DEPTH -> Unit
                tag.name == "url" -> {
                    val room = links < MAX_LINKS && !out.angle
                    val stop = if (tag.arg == null && room) bareUrlEnd(text, i) else -1
                    val bare = if (stop >= 0) linkTarget(decode(text.substring(i, stop))) else null
                    val target = if (room) tag.arg?.let { linkTarget(decode(it)) } else null
                    when {
                        bare != null -> {
                            if (out.markup("<$bare>")) links++
                            i = stop + URL_END.length
                        }
                        target != null && out.open("[", "](<$target>)") -> {
                            links++
                            stack += Open(tag.name, "](<$target>)")
                        }
                        else -> stack += Open(tag.name, "")
                    }
                }
                else -> {
                    val (opener, closer) = MARKUP[tag.name] ?: ("" to "")
                    val emphasis = tag.name in EMPHASIS
                    if (emphasis && stack.any { it.at >= 0 && MARKUP.getValue(it.name).first == opener }) {
                        stack += Open(tag.name, "")
                    } else {
                        if (tag.name in OWN_LINE) out.lineStart(quotes > 0)
                        val from = out.length
                        val afterDelimiter = out.afterDelimiter
                        if (out.open(opener, closer, emphasis)) {
                            stack += if (emphasis) Open(tag.name, closer, from, out.length, afterDelimiter) else Open(tag.name, closer)
                            if (tag.name == "quote") quotes++
                        }
                    }
                }
            }
        }
        if (out.full) out.ellipsis()
        while (stack.isNotEmpty()) close(stack.removeAt(stack.size - 1))
        return out.toString().trim()
    }

    /**
     * The markdown under construction, never longer than [max]: room stays free for the closer of everything open and for
     * the ellipsis of a cut, and a piece that does not fit is left out whole and ends the conversion ([full]).
     */
    private class Output(private val max: Int) {
        private val text = StringBuilder()
        private var held = 1
        private var cut = false

        /** Whether the last thing written is the opening delimiter of an emphasis, which whitespace right after it would stop. */
        var afterDelimiter = false
            private set
        var full = false
            private set

        /**
         * Whether a `<` somebody else wrote has no space and no `>` after it yet. Discord takes `<`, anything without
         * those two, `:/`, anything, `>` for an address, so a link written now would lend that bracket its `:/`.
         */
        var angle = false
            private set

        private fun fits(length: Int): Boolean {
            if (!full && text.length + length + held <= max) return true
            full = true
            return false
        }

        /** Markup of the converter itself, written as it is. */
        fun markup(piece: String): Boolean {
            val apart = afterDelimiter && isSpace(piece.first().code)
            if (!fits(piece.length + (if (apart) 1 else 0))) return false
            if (apart) text.append(GAP)
            text.append(piece)
            afterDelimiter = false
            return true
        }

        /**
         * Opens what [close] has to end; the room for [closer] is kept until then. An [emphasis] opener keeps one more
         * for the gap that parts its closer from whitespace before it.
         */
        fun open(opener: String, closer: String, emphasis: Boolean = false): Boolean {
            val extra = if (emphasis) 1 else 0
            val apart = emphasis && opener.isNotEmpty() && text.isNotEmpty() && text.last() == opener.first()
            if (!fits(opener.length + closer.length + extra + (if (apart) 1 else 0))) return false
            if (apart) text.append(GAP)
            text.append(opener)
            held += closer.length + extra
            if (opener.isNotEmpty()) afterDelimiter = emphasis
            return true
        }

        /** The output length, to tell later whether anything was written since. */
        val length: Int get() = text.length

        /**
         * Ends the emphasis [entry] with [closer], parted by a gap from whitespace before it, which Discord would not take
         * for the end of the emphasis. One that holds nothing takes back exactly what its opening wrote, from [Open.from]
         * to [Open.at], and nothing else: the output can only stand at [Open.at] again when nothing was written since,
         * because what an inner tag takes back never reaches below where that tag opened, after [Open.at].
         */
        fun closeEmphasis(closer: String, entry: Open) {
            held -= closer.length + 1
            if (text.length == entry.at) {
                text.setLength(entry.from)
                afterDelimiter = entry.afterDelimiter
                return
            }
            afterDelimiter = false
            if (isSpace(text.last().code)) text.append(GAP)
            text.append(closer)
        }

        fun close(closer: String) {
            held -= closer.length
            text.append(closer)
        }

        /** Ends a link with [closer], which holds its address, or as text in brackets when its label left a `<` open ([angle]). */
        fun endLink(closer: String) {
            held -= closer.length
            text.append(if (angle) "]" else closer)
        }

        /** Ends a quote: its last line when that holds something, else the prefix of the line it never used. */
        fun endQuote() {
            held -= 1
            if (text.endsWith("\n> ")) text.setLength(text.length - 2) else text.append('\n')
        }

        /** Marks the place of the cut, once; its room was kept from the start. */
        fun ellipsis() {
            if (cut) return
            cut = true
            held -= 1
            text.append(ELLIPSIS)
        }

        fun newline(quoted: Boolean): Boolean = markup(if (quoted) "\n> " else "\n")

        fun lineStart(quoted: Boolean) {
            val prefixOnly = quoted && text.endsWith("> ") && (text.length == 2 || text[text.length - 3] == '\n')
            if (text.isNotEmpty() && text.last() != '\n' && !prefixOnly) newline(quoted)
        }

        /** The character of running text at [at] of [source], escaped where markdown would read it. */
        fun plain(source: String, at: Int): Boolean = put(source.codePointAt(at), escape = source[at] in ESCAPED)

        /**
         * A code block of [source] between [from] and [to], or nothing when it would show nothing: Discord reads a fence
         * without a character in it as text, and the next fence would then close it.
         */
        fun fence(source: String, from: Int, to: Int, quoted: Boolean) {
            val start = (from until to).firstOrNull { source[it] != '\n' } ?: return
            val end = (start until to).last { source[it] != '\n' } + 1
            val lineBreak = if (quoted) "\n> " else "\n"
            val closer = lineBreak + FENCE + lineBreak
            if (blank(source, start, end) || !fits(lineBreak.length + FENCE.length + lineBreak.length + PIECE + closer.length)) return
            lineStart(quoted)
            open(FENCE + lineBreak, closer)
            body(source, start, end) { point ->
                when (point) {
                    '\n'.code -> markup(lineBreak)
                    '`'.code -> put(point, gapAfter = true)
                    else -> put(point)
                }
            }
            close(closer)
        }

        /**
         * Inline code of [source] between [from] and [to], or nothing when it would show nothing. A backtick of the body
         * becomes `'` and a line break a space, and a gap parts it from a backtick before it, so the span ends where it is
         * closed and never joins its neighbour.
         */
        fun span(source: String, from: Int, to: Int) {
            val start = (from until to).firstOrNull { source[it] != '\n' } ?: return
            val end = (start until to).last { source[it] != '\n' } + 1
            val apart = text.endsWith('`')
            if (blank(source, start, end) || !fits((if (apart) 1 else 0) + 1 + PIECE + 1)) return
            if (apart) text.append(GAP)
            open("`", "`")
            body(source, start, end) { point ->
                when (point) {
                    '`'.code -> put('\''.code)
                    '\n'.code -> put(' '.code)
                    else -> put(point)
                }
            }
            close("`")
        }

        private inline fun body(source: String, from: Int, to: Int, write: (Int) -> Boolean) {
            var at = from
            while (at < to) {
                val point = source.codePointAt(at)
                if (!write(point)) break
                at += Character.charCount(point)
            }
            if (full) ellipsis()
        }

        private fun blank(source: String, from: Int, to: Int): Boolean =
            (from until to).all { source[it].isWhitespace() || source[it].category == CharCategory.FORMAT }

        /**
         * The only way a character somebody else wrote reaches the output, in text and in code. The gaps go in here, as
         * the character is written, so no tag that emits nothing and no later step can bring `:` and `/` or `]` and `(`
         * together, and `@` and `<` never stand before what would make them a mention, a timestamp or a command.
         */
        private fun put(point: Int, escape: Boolean = false, gapAfter: Boolean = false): Boolean {
            val gapBefore = (point == '/'.code && text.endsWith(':')) || (point == '('.code && text.endsWith(']')) ||
                (afterDelimiter && isSpace(point))
            val gapBehind = gapAfter || point == '@'.code || point == '<'.code
            val extra = (if (gapBefore) 1 else 0) + (if (escape) 1 else 0) + (if (gapBehind) 1 else 0)
            if (!fits(Character.charCount(point) + extra)) return false
            afterDelimiter = false
            if (gapBefore) text.append(GAP)
            if (escape) text.append('\\')
            text.appendCodePoint(point)
            if (gapBehind) text.append(GAP)
            if (point == '<'.code) angle = true else if (point == ' '.code || point == '>'.code) angle = false
            return true
        }

        override fun toString(): String = text.toString()
    }

    /** The input with one kind of line break and without control characters and halves of a surrogate pair. */
    private fun readable(raw: String): String {
        val text = StringBuilder(raw.length)
        var at = 0
        while (at < raw.length) {
            val c = raw[at]
            val pair = c.isHighSurrogate() && at + 1 < raw.length && raw[at + 1].isLowSurrogate()
            when {
                pair -> text.append(c).append(raw[at + 1])
                c == '\r' -> if (at + 1 == raw.length || raw[at + 1] != '\n') text.append('\n')
                c == '\n' || c == '\t' || !(c.isISOControl() || c.isSurrogate()) -> text.append(c)
            }
            at += if (pair) 2 else 1
        }
        return text.toString()
    }

    /** The known tag between the brackets at [start] and [end], or null when they hold something else. */
    private fun tag(text: String, start: Int, end: Int): Tag? {
        val closing = text[start + 1] == '/'
        val from = if (closing) start + 2 else start + 1
        var to = from
        while (to < end && (text[to] in 'a'..'z' || text[to] in 'A'..'Z' || text[to] == '*')) to++
        val name = text.substring(from, to).lowercase(Locale.ROOT)
        if (name !in MARKUP && name !in DROPPED && name !in STRIPPED && name !in STRUCTURE) return null
        val arg = if (to < end && text[to] == '=') text.substring(to + 1, end).trim().trim('"', '\'') else null
        return Tag(name, arg, closing)
    }

    /** Index of the `[/url]` that ends a body without a tag starting at [from], or -1 when [MAX_URL] characters hold none. */
    private fun bareUrlEnd(text: String, from: Int): Int {
        for (index in from until minOf(text.length, from + MAX_URL + 1)) {
            if (text[index] == '[') return if (text.startsWith(URL_END, index, ignoreCase = true)) index else -1
        }
        return -1
    }

    /** Index of the `]` that ends the tag opened at [start], or -1 when there is none within [MAX_TAG] characters or another `[` comes first. */
    private fun tagEnd(text: String, start: Int): Int {
        val limit = minOf(text.length, start + MAX_TAG)
        for (index in start + 1 until limit) {
            when (text[index]) {
                ']' -> return if (index > start + 1) index else -1
                '[', '\n' -> return -1
            }
        }
        return -1
    }

    /** Writes the character of running text at [at], an entity decoded, and returns the index after it. */
    private fun plain(text: String, at: Int, out: Output, quoted: Boolean): Int {
        if (text[at] == '&') {
            for ((entity, value) in ENTITIES) {
                if (text.startsWith(entity, at, ignoreCase = true)) {
                    out.plain(value, 0)
                    return at + entity.length
                }
            }
        }
        if (text[at] == '\n') out.newline(quoted) else out.plain(text, at)
        return at + Character.charCount(text.codePointAt(at))
    }

    private fun decode(value: String): String {
        var result = value
        for ((entity, plain) in ENTITIES) result = result.replace(entity, plain, ignoreCase = true)
        return result
    }

    /**
     * The address a link to [url] is written with, or null when [url] may not be linked. It is https, a host of ASCII letters,
     * digits, dots and hyphens without a port, a slash, and after that only letters, digits and [URL_PLAIN]: `*`, `_`,
     * `~`, `:` and everything else are percent-encoded. So a delimiter next to the link finds no partner inside it, no
     * second address starts in it, and text that follows a link Discord did not read as one cannot reach the host.
     */
    private fun linkTarget(url: String): String? {
        if (url.length !in HTTPS.length + 1..MAX_URL || !url.startsWith(HTTPS) || !alphanumeric(url[HTTPS.length].code)) return null
        var at = HTTPS.length
        while (at < url.length && (alphanumeric(url[at].code) || url[at] == '.' || url[at] == '-')) at++
        if (at < url.length && url[at] !in "/?#") return null
        val target = StringBuilder(url.length + 1).append(url, 0, at)
        if (at == url.length || url[at] != '/') target.append('/')
        while (at < url.length && target.length <= MAX_URL) {
            val point = url.codePointAt(at)
            at += Character.charCount(point)
            when {
                point <= ' '.code || point == DELETE || (point < DELETE && point.toChar() in URL_REFUSED) -> return null
                alphanumeric(point) || (point < DELETE && point.toChar() in URL_PLAIN) -> target.appendCodePoint(point)
                else -> for (byte in String(Character.toChars(point)).toByteArray(Charsets.UTF_8)) {
                    target.append('%').append(HEX[(byte.toInt() shr 4) and 0xF]).append(HEX[byte.toInt() and 0xF])
                }
            }
        }
        return target.toString().takeIf { it.length <= MAX_URL }
    }

    private fun alphanumeric(point: Int): Boolean = point in 'a'.code..'z'.code || point in 'A'.code..'Z'.code || point in '0'.code..'9'.code
}
