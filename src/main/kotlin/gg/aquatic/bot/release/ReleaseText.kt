package gg.aquatic.bot.release

import gg.aquatic.bot.text.LineCut
import gg.aquatic.bot.text.UntrustedText

/** Turns the text of a release payload, which anybody who can publish a release controls, into text that is safe to post. */
internal object ReleaseText {
    const val MAX_TITLE = 256
    const val MAX_CHANGELOG = 3500
    const val NO_CHANGELOG = "No changelog was provided."
    const val NO_BBB_CHANGELOG = "The changelog of this version is on BuiltByBit."

    /** [UntrustedText.clean] cut to [MAX_CHANGELOG], or [NO_CHANGELOG] when nothing is left. */
    fun changelog(raw: String): String = UntrustedText.clean(raw, MAX_CHANGELOG).ifEmpty { NO_CHANGELOG }

    /**
     * The BBCode of a BuiltByBit update as Discord markdown of at most [MAX_CHANGELOG] characters, or [NO_BBB_CHANGELOG]
     * when nothing is left. The converter cleans and cuts by itself: a step after it could undo what it decided.
     */
    fun bbbChangelog(raw: String): String = BbCodeMarkdown.convert(raw, MAX_CHANGELOG).ifEmpty { NO_BBB_CHANGELOG }

    fun title(productName: String, releaseName: String?, tag: String): String {
        val bare = ChangelogMatch.normalise(tag)
        val label = releaseName?.trim()?.takeIf { it.isNotEmpty() && !it.contains(tag, ignoreCase = true) && !it.equals(bare, ignoreCase = true) }
        val text = listOfNotNull(productName, tag, label?.let { "- $it" }).joinToString(" ")
        return LineCut.cut(text.filter { !Character.isISOControl(it) }, MAX_TITLE)
    }
}
