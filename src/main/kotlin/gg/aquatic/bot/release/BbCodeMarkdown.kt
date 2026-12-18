package gg.aquatic.bot.release

import java.util.Locale

/**
 * Converts the BBCode of a BuiltByBit update, which any account that can edit the resource controls, to Discord markdown
 * of a bounded length. Control characters leave the input before anything is decided on it, and every character reaches
 * the output through [Output], the one place that decides what Discord may read as markup; nothing rewrites the output
 * afterwards. One forward pass with a bounded stack of open tags, so the time is linear in the input and nesting is capped.
 *
 * Only a link whose target is a short https address with no whitespace, parentheses, angle brackets or `@` becomes a
 * link, at most [MAX_LINKS] of them. Everywhere else, code included, an invisible space stands between `:` and `/`,
 * between `]` and `(` and after `@`, so no address, masked link or mention forms there however Discord pairs the rest;
 * brackets, backslashes and backticks of the text are escaped. A code tag that would show nothing emits nothing, inline
 * code holds no backtick (it becomes `'`) and keeps apart from the span before it, and a cut closes what is open, so no
 * code delimiter pairs with one the converter did not mean.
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

    /** The widest piece written at once: a surrogate pair, or a character with its escape or its gap. */
    private const val PIECE = 2
    private const val ESCAPED = "[]<>\\`"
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
    private val OWN_LINE = setOf("heading", "list", "quote")
    private val ENTITIES = listOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'")

    private class Open(val name: String, val close: String)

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
                else -> out.close(entry.close)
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
                    val target = tag.arg?.let(::decode)
                    val stop = if (target == null && links < MAX_LINKS) bareUrlEnd(text, i) else -1
                    val bare = if (stop >= 0) decode(text.substring(i, stop)).takeIf(::safeUrl) else null
                    when {
                        bare != null -> {
                            if (out.markup("<$bare>")) links++
                            i = stop + URL_END.length
                        }
                        target != null && links < MAX_LINKS && safeUrl(target) && out.open("[", "]($target)") -> {
                            links++
                            stack += Open(tag.name, "]($target)")
                        }
                        else -> stack += Open(tag.name, "")
                    }
                }
                else -> {
                    if (tag.name in OWN_LINE) out.lineStart(quotes > 0)
                    val (opener, closer) = MARKUP[tag.name] ?: ("" to "")
                    if (out.open(opener, closer)) {
                        stack += Open(tag.name, closer)
                        if (tag.name == "quote") quotes++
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
        var full = false
            private set

        private fun fits(length: Int): Boolean {
            if (!full && text.length + length + held <= max) return true
            full = true
            return false
        }

        /** Markup of the converter itself, written as it is. */
        fun markup(piece: String): Boolean = fits(piece.length).also { if (it) text.append(piece) }

        /** Opens what [close] has to end; the room for [closer] is kept until then. */
        fun open(opener: String, closer: String): Boolean {
            if (!fits(opener.length + closer.length)) return false
            text.append(opener)
            held += closer.length
            return true
        }

        fun close(closer: String) {
            held -= closer.length
            text.append(closer)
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
         * The only way a character somebody else wrote reaches the output. The gaps go in here, as the character is
         * written, so no tag that emits nothing and no later step can bring `:` and `/` or `]` and `(` together.
         */
        private fun put(point: Int, escape: Boolean = false, gapAfter: Boolean = false): Boolean {
            val gapBefore = (point == '/'.code && text.endsWith(':')) || (point == '('.code && text.endsWith(']'))
            val gapBehind = gapAfter || point == '@'.code
            val extra = (if (gapBefore) 1 else 0) + (if (escape) 1 else 0) + (if (gapBehind) 1 else 0)
            if (!fits(Character.charCount(point) + extra)) return false
            if (gapBefore) text.append(GAP)
            if (escape) text.append('\\')
            text.appendCodePoint(point)
            if (gapBehind) text.append(GAP)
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

    private fun safeUrl(url: String): Boolean =
        url.length in 9..MAX_URL && url.startsWith("https://") &&
            url.none { it.isWhitespace() || Character.isISOControl(it) || it in "()<>[]\\@\"|`" }
}
