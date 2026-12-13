package gg.aquatic.bot.text

/** Shortens a line to at most [maxLength] characters, never leaving half of a surrogate pair (an emoji) at the cut. */
internal object LineCut {
    private const val ELLIPSIS = "…"

    fun cut(text: String, maxLength: Int): String {
        require(maxLength >= 2) { "maxLength must be at least 2: $maxLength" }
        if (text.length <= maxLength) return text
        var end = maxLength - 1
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end) + ELLIPSIS
    }
}
