package gg.aquatic.bot.showcase

import java.security.MessageDigest

/**
 * What one showcase message shows, independent of Discord: a title, fields, link buttons and the footer that marks the
 * message as the bot's showcase. It holds no timestamps, so equal cards have equal [hash] and an unchanged one is not edited.
 */
data class ShowcaseCard(
    val title: String,
    val fields: List<ShowcaseField> = emptyList(),
    val buttons: List<ShowcaseButton> = emptyList(),
    val footer: String = MARKER,
    val action: ShowcaseAction? = null,
) {
    /** SHA-256 in hex over every part, each prefixed with its length so no two different cards share an encoding. */
    val hash: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        fun part(text: String) = digest.update("${text.length}:$text".toByteArray(Charsets.UTF_8))
        part(title)
        part(footer)
        part(fields.size.toString())
        fields.forEach { part(it.name); part(it.value); part(it.inline.toString()) }
        part(buttons.size.toString())
        buttons.forEach { part(it.label); part(it.url) }
        action?.let { part(it.label); part(it.customId) }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** The footer text that tells a showcase message from any other message of the bot. */
        const val MARKER = "Aquatic showcase"
    }
}
