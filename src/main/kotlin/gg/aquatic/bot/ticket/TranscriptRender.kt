package gg.aquatic.bot.ticket

import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Turns a thread's messages into the text of a transcript, capped in bytes and cut only between code points. */
object TranscriptRender {
    const val MAX_BYTES = 2 * 1024 * 1024

    private const val CUT_MARKER = "[transcript cut at the size limit]\n"
    private const val OMITTED_MARKER = "[earlier messages are not part of this transcript]\n"
    private const val INDENT = "    "
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)

    /** [truncated] is true when messages are missing, either because the thread was longer than the history limit or the text hit the cap. */
    data class Rendered(val text: String, val truncated: Boolean)

    fun render(history: ThreadHistory, maxBytes: Int = MAX_BYTES, onPart: (Long?, String) -> Unit = { _, _ -> }): Rendered {
        val budget = maxBytes - size(CUT_MARKER)
        val out = StringBuilder()
        fun append(author: Long?, text: String) {
            out.append(text)
            onPart(author, text)
        }
        var used = 0
        var truncated = history.truncated
        if (history.truncated) {
            append(null, OMITTED_MARKER)
            used += size(OMITTED_MARKER)
        }
        for (line in history.lines) {
            val text = format(line)
            val bytes = size(text)
            if (used + bytes > budget) {
                append(line.authorId, fit(text, budget - used))
                append(null, CUT_MARKER)
                truncated = true
                break
            }
            append(line.authorId, text)
            used += bytes
        }
        return Rendered(out.toString(), truncated)
    }

    /** The UTF-8 length of [text] with an unpaired surrogate counted at its widest, so a count is never too small. */
    fun size(text: String): Int {
        var total = 0
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            total += width(point)
            index += Character.charCount(point)
        }
        return total
    }

    private fun fit(text: String, limit: Int): String {
        var total = 0
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            total += width(point)
            if (total > limit) break
            index += Character.charCount(point)
        }
        return text.substring(0, index)
    }

    private fun width(point: Int): Int = when {
        point < 0x80 -> 1
        point < 0x800 -> 2
        point < 0x10000 -> 3
        else -> 4
    }

    private fun format(line: TranscriptLine): String {
        val out = StringBuilder("[").append(STAMP.format(line.at)).append(" UTC] ").append(line.author).append(':')
        val content = line.content.replace("\r\n", "\n").replace('\r', '\n')
        if (content.isNotEmpty()) out.append(' ').append(content.replace("\n", "\n$INDENT"))
        out.append('\n')
        line.attachmentUrls.forEach { out.append(INDENT).append("attachment: ").append(it).append('\n') }
        return out.toString()
    }
}
