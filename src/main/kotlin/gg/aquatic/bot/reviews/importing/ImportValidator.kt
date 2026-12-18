package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.ReviewText
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Applies the row rules to untrusted rows; nothing is stored unless every row passes. [products] maps slug to id, archived ones included. */
class ImportValidator(
    private val products: Map<String, Long>,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun validate(rows: List<ImportRow>): ValidatedRows {
        val problems = mutableListOf<ImportProblem>()
        val reviews = mutableListOf<ImportedReview>()
        val firstSeen = HashMap<String, Int>()
        rows.forEachIndexed { index, row ->
            val number = index + 1
            val found = RowCheck(number, row).run()
            problems += found.problems
            val review = found.review
            if (review != null) {
                val earlier = firstSeen.putIfAbsent(review.hash, number)
                if (earlier != null) problems += ImportProblem(number, null, "repeats row $earlier")
                reviews += review
            }
        }
        return if (problems.isEmpty()) ValidatedRows.Valid(reviews) else ValidatedRows.Invalid(problems.take(MAX_PROBLEMS))
    }

    private class RowResult(val problems: List<ImportProblem>, val review: ImportedReview?)

    private inner class RowCheck(private val number: Int, private val row: ImportRow) {
        private val problems = mutableListOf<ImportProblem>()

        fun run(): RowResult {
            row.fields.keys.filter { it !in ImportRow.KEYS }.forEach { fail(it.take(40), "unknown field") }
            val author = author()
            val text = text()
            val slug = optionalText(ImportRow.PRODUCT)?.trim()?.lowercase()
            val productId = slug?.let { products[it] ?: null.also { _ -> fail(ImportRow.PRODUCT, "unknown product") } }
            val rating = rating()
            val date = date()
            val sourceUrl = sourceUrl()
            if (problems.isNotEmpty() || author == null || text == null) return RowResult(problems, null)
            val hash = ImportHash.of(author, text, slug, rating, date, sourceUrl)
            return RowResult(problems, ImportedReview(hash, author, productId, rating, text, date, sourceUrl))
        }

        private fun fail(field: String, problem: String) {
            problems += ImportProblem(number, field, problem)
        }

        private fun raw(field: String): JsonPrimitive? = when (val element = row.fields[field]) {
            null, JsonNull -> null
            is JsonPrimitive -> element
            else -> null.also { fail(field, "must be a single value") }
        }

        private fun optionalText(field: String): String? {
            val primitive = raw(field) ?: return null
            if (!primitive.isString) return null.also { fail(field, "must be text") }
            return primitive.content.takeIf { it.isNotBlank() }
        }

        private fun required(field: String): String? {
            val element = row.fields[field]
            if (element == null || element is JsonNull) return null.also { fail(field, "is required") }
            if (element !is JsonPrimitive) return null.also { fail(field, "must be a single value") }
            if (!element.isString) return null.also { fail(field, "must be text") }
            return element.content.takeIf { it.isNotBlank() } ?: null.also { fail(field, "is required") }
        }

        private fun author(): String? {
            val value = required(ImportRow.AUTHOR) ?: return null
            return ReviewText.author(value) ?: null.also { fail(ImportRow.AUTHOR, "must be 1 to ${ReviewText.MAX_AUTHOR} characters without control characters") }
        }

        private fun text(): String? {
            val value = required(ImportRow.TEXT) ?: return null
            val clean = Normalizer.normalize(value.replace("\r\n", "\n"), Normalizer.Form.NFC).trim()
            if (clean.codePointCount(0, clean.length) > MAX_TEXT) return null.also { fail(ImportRow.TEXT, "must be at most $MAX_TEXT characters") }
            if (clean.codePoints().anyMatch { !plain(it) }) return null.also { fail(ImportRow.TEXT, "must not contain control characters") }
            return clean
        }

        private fun rating(): Int? {
            val primitive = raw(ImportRow.RATING) ?: return null
            val content = primitive.content.trim()
            if (primitive.isString && content.isEmpty()) return null
            val value = content.toIntOrNull()
            if (value == null || value !in 1..5) return null.also { fail(ImportRow.RATING, "must be a whole number from 1 to 5") }
            return value
        }

        private fun date(): Instant? {
            val value = optionalText(ImportRow.DATE)?.trim() ?: return null
            val parsed = try {
                if (DAY.matches(value)) LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant() else Instant.parse(value)
            } catch (_: DateTimeException) {
                return null.also { fail(ImportRow.DATE, "must be YYYY-MM-DD or an ISO instant such as 2026-01-31T10:00:00Z") }
            }
            if (parsed < EARLIEST || parsed > clock.instant().plus(1, ChronoUnit.DAYS)) {
                return null.also { fail(ImportRow.DATE, "must be between 2000-01-01 and tomorrow") }
            }
            return parsed.truncatedTo(ChronoUnit.MICROS)
        }

        private fun sourceUrl(): String? {
            val value = optionalText(ImportRow.SOURCE_URL)?.trim() ?: return null
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null.also { fail(ImportRow.SOURCE_URL, "must be a valid https link") }
            }
            val valid = value.length <= MAX_URL && uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrEmpty() && uri.userInfo == null && value.none { Character.isISOControl(it) }
            return if (valid) value else null.also { fail(ImportRow.SOURCE_URL, "must be an https link of at most $MAX_URL characters without credentials") }
        }
    }

    private fun plain(point: Int): Boolean =
        point == '\n'.code || (!Character.isISOControl(point) && Character.getType(point) != Character.SURROGATE.toInt())

    private companion object {
        const val MAX_TEXT = 2000
        const val MAX_URL = 512
        const val MAX_PROBLEMS = 100
        val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        val EARLIEST: Instant = Instant.parse("2000-01-01T00:00:00Z")
    }
}
