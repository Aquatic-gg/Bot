package gg.aquatic.bot.verify.review

import gg.aquatic.bot.text.LineCut
import java.net.URI

/**
 * Judges a proof upload by its metadata only. The member controls every value, so the type, size and host are matched against
 * fixed lists, and the file name is stripped of control characters and markdown before staff see it.
 */
object ProofCheck {
    const val MAX_SIZE = 8L * 1024 * 1024
    const val MAX_NAME = 100
    const val MAX_URL = 512

    private const val FALLBACK_NAME = "proof"
    private val TYPES = setOf("image/png", "image/jpeg", "image/webp", "application/pdf")
    private val HOSTS = setOf("cdn.discordapp.com", "media.discordapp.net")
    private val MARKDOWN = setOf('`', '*', '_', '~', '|', '>', '[', ']', '(', ')', '<', '\\', '#')

    /** The accepted proof, or null when the type, size or link is not one the bot takes. */
    fun check(name: String?, contentType: String?, size: Long, url: String?): Proof? {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it in TYPES } ?: return null
        if (size < 1 || size > MAX_SIZE) return null
        val link = url?.takeIf { it.length <= MAX_URL && isDiscordCdn(it) } ?: return null
        return Proof(cleanName(name), type, size.toInt(), link)
    }

    private fun isDiscordCdn(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: java.net.URISyntaxException) {
            return false
        }
        return uri.scheme == "https" && uri.host?.lowercase() in HOSTS && uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    }

    private fun cleanName(raw: String?): String {
        val kept = raw.orEmpty().filter { !Character.isISOControl(it) && it !in MARKDOWN && Character.getType(it) != Character.FORMAT.toInt() }.trim()
        return LineCut.cut(kept.ifEmpty { FALLBACK_NAME }, MAX_NAME)
    }
}
