package gg.aquatic.bot.release

import gg.aquatic.bot.text.LineCut
import gg.aquatic.bot.text.UntrustedText

/** Turns the text of a release payload, which anybody who can publish a release controls, into text that is safe to post. */
internal object ReleaseText {
    const val MAX_TITLE = 256
    const val MAX_CHANGELOG = 3500
    const val NO_CHANGELOG = "No changelog was provided."
    const val NO_BBB_CHANGELOG = "The changelog of this version is on BuiltByBit."
    private const val FENCE_ROOM = 4

    /** [UntrustedText.clean] cut to [MAX_CHANGELOG], or [NO_CHANGELOG] when nothing is left. */
    fun changelog(raw: String): String = UntrustedText.clean(raw, MAX_CHANGELOG).ifEmpty { NO_CHANGELOG }

    /**
     * The BBCode of a BuiltByBit update as Discord markdown, cleaned and cut to [MAX_CHANGELOG]; a code fence the cut left
     * open is closed again. [NO_BBB_CHANGELOG] when nothing is left.
     */
    fun bbbChangelog(raw: String): String {
        val cleaned = UntrustedText.clean(BbCodeMarkdown.convert(raw), MAX_CHANGELOG - FENCE_ROOM)
        if (cleaned.isEmpty()) return NO_BBB_CHANGELOG
        return if (countFences(cleaned) % 2 == 1) "$cleaned\n```" else cleaned
    }

    private fun countFences(text: String): Int {
        var count = 0
        var at = text.indexOf("```")
        while (at >= 0) {
            count++
            at = text.indexOf("```", at + 3)
        }
        return count
    }

    fun title(productName: String, releaseName: String?, tag: String): String {
        val bare = ChangelogMatch.normalise(tag)
        val label = releaseName?.trim()?.takeIf { it.isNotEmpty() && !it.contains(tag, ignoreCase = true) && !it.equals(bare, ignoreCase = true) }
        val text = listOfNotNull(productName, tag, label?.let { "- $it" }).joinToString(" ")
        return LineCut.cut(text.filter { !Character.isISOControl(it) }, MAX_TITLE)
    }
}
