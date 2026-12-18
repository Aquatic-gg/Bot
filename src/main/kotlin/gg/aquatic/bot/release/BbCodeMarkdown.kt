package gg.aquatic.bot.release

import java.util.Locale

/**
 * Converts the BBCode of a BuiltByBit update, which any account that can edit the resource controls, to Discord markdown.
 * One forward pass with a bounded stack of open tags, so the time is linear in the input and nesting is capped. Only a
 * link whose target is a short https address with no whitespace, parentheses, angle brackets or `@` becomes a link, at
 * most [MAX_LINKS] of them; every other bracket in the text is escaped so raw markdown links cannot render, and every
 * other `scheme://`, code included, gets an invisible space so Discord does not turn it into a link outside that cap.
 * Inline code holds no backtick (it becomes `'`) and an empty code tag emits nothing, so no code delimiter can pair with
 * one the converter did not mean.
 */
internal object BbCodeMarkdown {
    const val MAX_LINKS = 10
    const val MAX_OUTPUT = 128 * 1024
    private const val MAX_DEPTH = 32
    private const val MAX_TAG = 300
    private const val MAX_URL = 300
    private const val FENCE = "```"
    private const val NEUTRAL_SCHEME = ":/\u200B/"
    private const val KEEP_SCHEME = '\uE000'
    private val DROPPED = setOf("img", "media", "attach", "video")
    private val STRIPPED = setOf(
        "size", "color", "font", "align", "center", "left", "right", "indent", "table", "tr", "td", "th", "highlight", "hr", "php", "html",
    )
    private val STRUCTURE = setOf("url", "code", "icode", "list", "quote", "heading", "*")
    private val MARKS = mapOf("b" to "**", "i" to "*", "u" to "__", "s" to "~~", "spoiler" to "||")
    private val ENTITIES = listOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'")

    private class Open(val name: String, val close: String, val urlStart: Int = -1)

    fun convert(raw: String): String {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').replace(KEEP_SCHEME.toString(), "")
        val out = StringBuilder()
        val stack = ArrayList<Open>()
        var links = 0
        var quotes = 0
        var dropping = 0
        var codeUnclosed = false
        var inlineUnclosed = false
        var i = 0

        fun newline() {
            out.append('\n')
            if (quotes > 0) out.append("> ")
        }

        fun lineStart() {
            val quotePrefixOnly = quotes > 0 && out.endsWith("> ") && (out.length == 2 || out[out.length - 3] == '\n')
            if (out.isNotEmpty() && out.last() != '\n' && !quotePrefixOnly) newline()
        }

        fun closeEntry(entry: Open) {
            if (entry.name == "url" && entry.urlStart >= 0) {
                val candidate = out.substring(entry.urlStart)
                out.setLength(entry.urlStart)
                if (links < MAX_LINKS && safeUrl(candidate)) {
                    links++
                    out.append('<').append(keepScheme(candidate)).append('>')
                } else {
                    out.append(candidate)
                }
            } else {
                out.append(entry.close)
            }
            when (entry.name) {
                "quote" -> {
                    quotes--
                    if (out.endsWith("\n> ")) out.setLength(out.length - 2) else out.append('\n')
                }
                in DROPPED -> dropping--
            }
        }

        while (i < text.length && out.length < MAX_OUTPUT) {
            val c = text[i]
            if (c == '[') {
                val end = tagEnd(text, i)
                if (end > 0) {
                    val tag = text.substring(i + 1, end)
                    val closing = tag.startsWith("/")
                    val body = if (closing) tag.substring(1) else tag
                    val name = body.takeWhile { it.isLetter() || it == '*' }.lowercase(Locale.ROOT)
                    val arg = body.substring(name.length).removePrefix("=").trim().trim('"', '\'').takeIf { body.startsWith("$name=", ignoreCase = true) }
                    if (name in MARKS || name in DROPPED || name in STRIPPED || name in STRUCTURE) {
                        i = end + 1
                        if (name == "*" && !closing) {
                            if (dropping == 0) {
                                lineStart()
                                out.append("- ")
                            }
                        } else if (closing) {
                            val index = stack.indexOfLast { it.name == name }
                            if (index >= 0) {
                                while (stack.size > index) closeEntry(stack.removeAt(stack.size - 1))
                            }
                        } else if (name == "code" || name == "icode") {
                            val closer = "[/$name]"
                            val unclosed = if (name == "code") codeUnclosed else inlineUnclosed
                            val stop = if (unclosed) -1 else text.indexOf(closer, i, ignoreCase = true)
                            if (stop < 0) {
                                if (name == "code") codeUnclosed = true else inlineUnclosed = true
                            } else {
                                val content = text.substring(i, stop).trim('\n')
                                // An empty span or fence would leave bare backticks that pair with the next code delimiter.
                                if (dropping == 0 && content.isNotBlank()) {
                                    if (name == "code") {
                                        lineStart()
                                        val lineBreak = if (quotes > 0) "\n> " else "\n"
                                        out.append(FENCE).append(lineBreak).append(breakTicks(content).replace("\n", lineBreak))
                                            .append(lineBreak).append(FENCE)
                                        newline()
                                    } else {
                                        out.append('`').append(content.replace('`', '\'').replace('\n', ' ')).append('`')
                                    }
                                }
                                i = stop + closer.length
                            }
                        } else if (stack.size < MAX_DEPTH) {
                            open(name, arg, out, ::lineStart, dropping, links)?.let { entry ->
                                stack += entry
                                when (name) {
                                    "quote" -> quotes++
                                    in DROPPED -> dropping++
                                    "url" -> if (entry.close.startsWith("](")) links++
                                }
                                Unit
                            }
                        }
                        continue
                    }
                }
                if (dropping == 0) out.append("\\[")
                i++
                continue
            }
            if (dropping > 0) {
                i++
                continue
            }
            i = plain(text, i, out, ::newline)
        }
        while (stack.isNotEmpty()) closeEntry(stack.removeAt(stack.size - 1))
        return out.toString().replace("://", NEUTRAL_SCHEME).replace(KEEP_SCHEME.toString(), "://").trim()
    }

    private fun open(
        name: String,
        arg: String?,
        out: StringBuilder,
        lineStart: () -> Unit,
        dropping: Int,
        links: Int,
    ): Open? {
        if (dropping > 0) return if (name in DROPPED) Open(name, "") else null
        return when (name) {
            in MARKS -> MARKS.getValue(name).let { mark -> out.append(mark); Open(name, mark) }
            "heading" -> {
                lineStart()
                out.append("**")
                Open(name, "**\n")
            }
            "list" -> {
                lineStart()
                Open(name, "\n")
            }
            "quote" -> {
                lineStart()
                out.append("> ")
                Open(name, "")
            }
            "url" -> {
                val target = arg?.let(::decode)
                when {
                    target == null -> Open(name, "", out.length)
                    links < MAX_LINKS && safeUrl(target) -> {
                        out.append('[')
                        Open(name, "](${keepScheme(target)})")
                    }
                    else -> Open(name, "")
                }
            }
            else -> Open(name, "")
        }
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

    /** Appends the character at [at], decoded and escaped, and returns the next index. */
    private fun plain(text: String, at: Int, out: StringBuilder, newline: () -> Unit): Int {
        val c = text[at]
        if (c == '&') {
            for ((entity, value) in ENTITIES) {
                if (text.startsWith(entity, at, ignoreCase = true)) {
                    appendEscaped(value[0], out)
                    return at + entity.length
                }
            }
        }
        if (c == '\n') newline() else appendEscaped(c, out)
        return at + 1
    }

    private fun appendEscaped(c: Char, out: StringBuilder) {
        if (c == '[' || c == ']' || c == '<' || c == '>' || c == '\\' || c == '`') out.append('\\')
        out.append(c)
    }

    /** Marks the `://` of a target that may stay a link; the final pass in [convert] breaks every other one, whatever tags split it. */
    private fun keepScheme(text: String): String = text.replace("://", "$KEEP_SCHEME")

    private fun breakTicks(text: String): String = text.replace("`", "`\u200B")

    private fun decode(value: String): String {
        var result = value
        for ((entity, plain) in ENTITIES) result = result.replace(entity, plain, ignoreCase = true)
        return result
    }

    private fun safeUrl(url: String): Boolean =
        url.length in 9..MAX_URL && url.startsWith("https://") &&
            url.none { it.isWhitespace() || Character.isISOControl(it) || it in "()<>[]\\@\"|`" }
}
