package gg.aquatic.bot.release

import gg.aquatic.bot.text.LineCut

/** Turns the text of a release payload, which anybody who can publish a release controls, into text that is safe to post. */
internal object ReleaseText {
    const val MAX_TITLE = 256
    const val MAX_CHANGELOG = 3500
    const val NO_CHANGELOG = "No changelog was provided."

    private const val ZERO_WIDTH_SPACE = "​"

    /** No control characters, no working mention syntax (the `@` is followed by an invisible space), cut to [MAX_CHANGELOG]. */
    fun changelog(raw: String): String {
        val cleaned = raw
            .replace("\r\n", "\n")
            .filter { it == '\n' || it == '\t' || !Character.isISOControl(it) }
            .replace("@", "@$ZERO_WIDTH_SPACE")
            .trim()
        return if (cleaned.isEmpty()) NO_CHANGELOG else LineCut.cut(cleaned, MAX_CHANGELOG)
    }

    fun title(productName: String, releaseName: String?, tag: String): String {
        val label = releaseName?.trim()?.takeIf { it.isNotEmpty() && !it.contains(tag, ignoreCase = true) }
        val text = listOfNotNull(productName, tag, label?.let { "- $it" }).joinToString(" ")
        return LineCut.cut(text.filter { !Character.isISOControl(it) }, MAX_TITLE)
    }
}
