package gg.aquatic.bot.reviews

import java.text.Normalizer

/**
 * What a stored review may contain. The text stays plain: nothing is escaped here, because the website renders it as text and
 * the Discord card escapes it on its own.
 */
object ReviewText {
    const val MAX_TEXT = 10_000
    const val MAX_AUTHOR = 64

    /** [raw] with line breaks as `\n`, controls and unpaired surrogates dropped, in NFC, cut at [MAX_TEXT] code points. */
    fun clean(raw: String): String {
        val normalised = Normalizer.normalize(raw.replace("\r\n", "\n"), Normalizer.Form.NFC)
        val out = StringBuilder(minOf(normalised.length, MAX_TEXT))
        var kept = 0
        var index = 0
        while (index < normalised.length && kept < MAX_TEXT) {
            val point = normalised.codePointAt(index)
            index += Character.charCount(point)
            if (point == NEWLINE || plain(point)) {
                out.appendCodePoint(point)
                kept++
            }
        }
        return out.toString()
    }

    /** A display name of 1 to [MAX_AUTHOR] characters without controls, trimmed and in NFC; null when [raw] is none. */
    fun author(raw: String): String? {
        val name = Normalizer.normalize(raw, Normalizer.Form.NFC).trim()
        if (name.isEmpty() || name.length > MAX_AUTHOR) return null
        return name.takeIf { it.codePoints().allMatch(::plain) }
    }

    private const val NEWLINE = '\n'.code

    private fun plain(point: Int): Boolean =
        !Character.isISOControl(point) && Character.getType(point) != Character.SURROGATE.toInt()
}
