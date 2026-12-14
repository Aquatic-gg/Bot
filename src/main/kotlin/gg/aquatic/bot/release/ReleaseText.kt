package gg.aquatic.bot.release

import gg.aquatic.bot.text.LineCut
import gg.aquatic.bot.text.UntrustedText

/** Turns the text of a release payload, which anybody who can publish a release controls, into text that is safe to post. */
internal object ReleaseText {
    const val MAX_TITLE = 256
    const val MAX_CHANGELOG = 3500
    const val NO_CHANGELOG = "No changelog was provided."

    /** [UntrustedText.clean] cut to [MAX_CHANGELOG], or [NO_CHANGELOG] when nothing is left. */
    fun changelog(raw: String): String = UntrustedText.clean(raw, MAX_CHANGELOG).ifEmpty { NO_CHANGELOG }

    fun title(productName: String, releaseName: String?, tag: String): String {
        val label = releaseName?.trim()?.takeIf { it.isNotEmpty() && !it.contains(tag, ignoreCase = true) }
        val text = listOfNotNull(productName, tag, label?.let { "- $it" }).joinToString(" ")
        return LineCut.cut(text.filter { !Character.isISOControl(it) }, MAX_TITLE)
    }
}
