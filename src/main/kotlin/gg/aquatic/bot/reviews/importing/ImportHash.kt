package gg.aquatic.bot.reviews.importing

import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant

/**
 * The identity of an uploaded review: the same content gives the same hash from JSON, from CSV or from a second upload.
 * The product and link slots of the earlier six-slot layout stay in the joined string, empty, so hashes and deletion
 * tombstones stored before reviews lost their product keep matching a repeated upload.
 */
object ImportHash {
    fun of(author: String, text: String, rating: Int?, date: Instant?): String {
        val joined = listOf(
            normalise(author),
            normalise(text),
            "",
            rating?.toString().orEmpty(),
            date?.toString().orEmpty(),
            "",
        ).joinToString(SEPARATOR)
        return MessageDigest.getInstance("SHA-256").digest(joined.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun normalise(value: String) = Normalizer.normalize(value.replace("\r\n", "\n"), Normalizer.Form.NFC).trim()

    private const val SEPARATOR = "\u001F"
}
