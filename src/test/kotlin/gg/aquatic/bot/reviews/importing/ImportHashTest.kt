package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.reviews.ImportedReview
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertIs

class ImportHashTest {
    private val validator = ImportValidator(Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC))

    private fun review(rows: List<ImportRow>): ImportedReview = assertIs<ValidatedRows.Valid>(validator.validate(rows)).reviews.single()

    private fun json(rating: Int = 5) = ImportRow(
        mapOf(
            "author" to JsonPrimitive("Jane"),
            "text" to JsonPrimitive("Great\nplugin"),
            "rating" to JsonPrimitive(rating),
            "date" to JsonPrimitive("2026-01-31"),
        ),
    )

    private fun csv(text: String) = assertIs<CsvParse.Rows>(CsvReader.read(text)).rows

    @Test
    fun `the same review as JSON and as CSV with CRLF and stray spaces has one hash`() {
        val fromCsv = review(csv("author,text,rating,date\r\n  Jane ,\"Great\r\nplugin \",5,2026-01-31T00:00:00Z\r\n"))

        assertEquals(review(listOf(json())).hash, fromCsv.hash)
    }

    @Test
    fun `another rating is another review`() {
        assertNotEquals(review(listOf(json(5))).hash, review(listOf(json(4))).hash)
    }

    @Test
    fun `composed and decomposed letters are one review`() {
        val composed = ImportRow(mapOf("author" to JsonPrimitive("Zo\u00e9"), "text" to JsonPrimitive("Fine")))
        val decomposed = ImportRow(mapOf("author" to JsonPrimitive("Zoe\u0301"), "text" to JsonPrimitive("Fine")))

        assertEquals(review(listOf(composed)).hash, review(listOf(decomposed)).hash)
    }

    @Test
    fun `the hash of a review without product or link is the one stored before`() {
        assertEquals("d8adaa15b4cec5a236d6eb4121f896881b71d50c6f0c93db5a58662d0f9592d2", ImportHash.of("Ann", "Great", 5, Instant.parse("2026-01-31T00:00:00Z")))
        assertEquals("d381c4ccc851095ba7736c5172c31a5032c06eb71c55b5ad7914c994d29fe0ae", ImportHash.of("Ann", "Great", 5, Instant.parse("2026-01-31T10:00:00.123456Z")))
        assertEquals("9213cb4a88217bd9171ef8a1aa35d65b3f88c160429452476ba69d7783d721cc", ImportHash.of("Ann", "Great", 5, Instant.parse("2026-01-31T10:00:00.120Z")))
        assertEquals("c18d081854974f56d5ef4e699ab6eb1a7dc6c4aa05318e9b5f648cee8a0e23f8", ImportHash.of("Ann", "Great", null, null))
    }

    @Test
    fun `the hash is 64 hex characters`() {
        assertEquals(64, review(listOf(json())).hash.length)
        assert(review(listOf(json())).hash.all { it in "0123456789abcdef" })
    }
}
