package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.reviews.ImportedReview
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ImportValidatorTest {
    private val clock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC)
    private val validator = ImportValidator(mapOf("crates" to 7L, "old-plugin" to 9L), clock)

    private fun row(vararg fields: Pair<String, JsonElement>) = ImportRow(mapOf("author" to JsonPrimitive("Jane"), "text" to JsonPrimitive("Great")) + fields)

    private fun problems(vararg rows: ImportRow) = assertIs<ValidatedRows.Invalid>(validator.validate(rows.toList())).problems

    private fun valid(vararg rows: ImportRow) = assertIs<ValidatedRows.Valid>(validator.validate(rows.toList())).reviews

    @ParameterizedTest(name = "{0}")
    @MethodSource("badFields")
    fun `a bad field names its row, field and problem`(name: String, field: String, value: JsonElement, fragment: String) {
        val found = problems(row(), row(field to value))

        assertEquals(listOf(2), found.map { it.row })
        assertEquals(field, found.single().field)
        assert(fragment in found.single().problem) { "'${found.single().problem}' lacks '$fragment'" }
    }

    @Test
    fun `an empty author or text and a missing one are all required`() {
        assertEquals(listOf("author", "text"), problems(ImportRow(emptyMap())).map { it.field })
        assertEquals(listOf("author", "text"), problems(row("author" to JsonPrimitive("  "), "text" to JsonPrimitive(""))).map { it.field })
    }

    @Test
    fun `limits are inclusive`() {
        val rows = valid(
            row("text" to JsonPrimitive("x".repeat(2000)), "author" to JsonPrimitive("a".repeat(64)), "rating" to JsonPrimitive(1)),
            row("text" to JsonPrimitive("y"), "rating" to JsonPrimitive(5), "date" to JsonPrimitive("2000-01-01")),
            row("text" to JsonPrimitive("z"), "date" to JsonPrimitive("2026-06-02T10:00:00Z")),
            row("text" to JsonPrimitive("w"), "sourceUrl" to JsonPrimitive("https://example.com/" + "p".repeat(492))),
        )

        assertEquals(4, rows.size)
    }

    @Test
    fun `a duplicate row is named with the row it repeats`() {
        val found = problems(row(), row("text" to JsonPrimitive("Other")), row("author" to JsonPrimitive(" Jane "), "text" to JsonPrimitive("Great\r\n")))

        assertEquals(listOf(ImportProblem(3, null, "repeats row 1")), found)
    }

    @Test
    fun `a legacy shaped row with only an author and a text is valid and store-wide, unrated and undated`() {
        val review = valid(row()).single()

        assertEquals(ImportedReview(review.hash, "Jane", null, null, "Great", null, null), review)
    }

    @Test
    fun `a full row resolves its product, also an archived one, and keeps its date`() {
        val review = valid(
            row(
                "product" to JsonPrimitive(" Old-Plugin "),
                "rating" to JsonPrimitive("4"),
                "date" to JsonPrimitive("2026-01-31"),
                "sourceUrl" to JsonPrimitive("https://example.com/r/1"),
            ),
        ).single()

        assertEquals(9L, review.productId)
        assertEquals(4, review.rating)
        assertEquals(Instant.parse("2026-01-31T00:00:00Z"), review.reviewedAt)
        assertEquals("https://example.com/r/1", review.sourceUrl)
    }

    @Test
    fun `empty optional cells count as absent`() {
        val review = valid(row("product" to JsonPrimitive(""), "rating" to JsonPrimitive(""), "date" to JsonPrimitive(" "), "sourceUrl" to JsonNull)).single()

        assertNull(review.productId)
        assertNull(review.rating)
        assertNull(review.reviewedAt)
        assertNull(review.sourceUrl)
    }

    @Test
    fun `errors are capped at 100`() {
        val found = problems(*Array(150) { row("rating" to JsonPrimitive(9)) })

        assertEquals(100, found.size)
    }

    companion object {
        private fun bad(name: String, field: String, value: JsonElement, fragment: String) = Arguments.of(name, field, value, fragment)

        @JvmStatic
        fun badFields() = listOf(
            bad("rating 0", "rating", JsonPrimitive(0), "1 to 5"),
            bad("rating 6", "rating", JsonPrimitive(6), "1 to 5"),
            bad("rating 4.5", "rating", JsonPrimitive(4.5), "1 to 5"),
            bad("rating text", "rating", JsonPrimitive("x"), "1 to 5"),
            bad("rating boolean", "rating", JsonPrimitive(true), "1 to 5"),
            bad("text of 2001", "text", JsonPrimitive("x".repeat(2001)), "at most 2000"),
            bad("text with a control", "text", JsonPrimitive("a\u0007b"), "control"),
            bad("text with a tab", "text", JsonPrimitive("a\tb"), "control"),
            bad("text as a number", "text", JsonPrimitive(5), "must be text"),
            bad("author with a control", "author", JsonPrimitive("Ja\u0007ne"), "control"),
            bad("author of 65", "author", JsonPrimitive("a".repeat(65)), "1 to 64"),
            bad("date before 2000", "date", JsonPrimitive("1999-12-31"), "between"),
            bad("date in two days", "date", JsonPrimitive("2026-06-03"), "between"),
            bad("date past tomorrow", "date", JsonPrimitive("2026-06-02T10:00:01Z"), "between"),
            bad("date as words", "date", JsonPrimitive("soon"), "YYYY-MM-DD"),
            bad("date 31 February", "date", JsonPrimitive("2026-02-31"), "YYYY-MM-DD"),
            bad("http link", "sourceUrl", JsonPrimitive("http://example.com/r"), "https"),
            bad("javascript link", "sourceUrl", JsonPrimitive("javascript:alert(1)"), "https"),
            bad("link with credentials", "sourceUrl", JsonPrimitive("https://user:pw@example.com/"), "credentials"),
            bad("link without a host", "sourceUrl", JsonPrimitive("https:///path"), "https"),
            bad("link of 513", "sourceUrl", JsonPrimitive("https://example.com/" + "p".repeat(493)), "512"),
            bad("link with a space", "sourceUrl", JsonPrimitive("https://example.com/a b"), "https"),
            bad("unknown product", "product", JsonPrimitive("nope"), "unknown product"),
            bad("unknown key", "stars", JsonPrimitive(5), "unknown field"),
            bad("object as a value", "author", JsonObject(emptyMap()), "single value"),
        )
    }
}
