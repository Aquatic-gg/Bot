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
    private val validator = ImportValidator(
        mapOf("crates" to 7L),
        Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC),
    )

    private fun review(rows: List<ImportRow>): ImportedReview = assertIs<ValidatedRows.Valid>(validator.validate(rows)).reviews.single()

    private fun json(rating: Int = 5) = ImportRow(
        mapOf(
            "author" to JsonPrimitive("Jane"),
            "text" to JsonPrimitive("Great\nplugin"),
            "product" to JsonPrimitive("crates"),
            "rating" to JsonPrimitive(rating),
            "date" to JsonPrimitive("2026-01-31"),
        ),
    )

    private fun csv(text: String) = assertIs<CsvParse.Rows>(CsvReader.read(text)).rows

    @Test
    fun `the same review as JSON and as CSV with CRLF and stray spaces has one hash`() {
        val fromCsv = review(csv("author,text,product,rating,date\r\n  Jane ,\"Great\r\nplugin \",CRATES,5,2026-01-31T00:00:00Z\r\n"))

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
    fun `the hash is 64 hex characters`() {
        assertEquals(64, review(listOf(json())).hash.length)
        assert(review(listOf(json())).hash.all { it in "0123456789abcdef" })
    }
}
