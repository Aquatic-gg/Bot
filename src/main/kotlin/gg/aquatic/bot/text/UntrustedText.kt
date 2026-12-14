package gg.aquatic.bot.text

/** Turns text that somebody else controls (a release changelog, a marketplace review) into text that is safe to post. */
internal object UntrustedText {
    private const val ZERO_WIDTH_SPACE = "\u200B"

    /**
     * No control characters other than line breaks and tabs, no working mention syntax (the `@` is followed by an
     * invisible space), trimmed and cut to [max] characters without splitting an emoji. Blank input gives an empty string.
     */
    fun clean(raw: String, max: Int): String {
        val cleaned = raw
            .replace("\r\n", "\n")
            .filter { it == '\n' || it == '\t' || !Character.isISOControl(it) }
            .replace("@", "@$ZERO_WIDTH_SPACE")
            .trim()
        return LineCut.cut(cleaned, max)
    }
}
