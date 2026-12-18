package gg.aquatic.bot.reviews.importing

import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant

/** The identity of an uploaded review: the same content gives the same hash from JSON, from CSV or from a second upload. */
object ImportHash {
    fun of(author: String, text: String, productSlug: String?, rating: Int?, date: Instant?, sourceUrl: String?): String {
        val joined = listOf(
            normalise(author),
            normalise(text),
            productSlug?.trim()?.lowercase().orEmpty(),
            rating?.toString().orEmpty(),
            date?.toString().orEmpty(),
            sourceUrl?.trim().orEmpty(),
        ).joinToString(SEPARATOR)
        return MessageDigest.getInstance("SHA-256").digest(joined.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun normalise(value: String) = Normalizer.normalize(value.replace("\r\n", "\n"), Normalizer.Form.NFC).trim()

    private const val SEPARATOR = "\u001F"
}
