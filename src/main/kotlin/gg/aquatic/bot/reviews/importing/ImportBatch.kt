package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.audit.Reason
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An upload of [MIN_ROWS] to [MAX_ROWS] rows, given as JSON rows or as CSV text, with the reason staff gave for it. */
data class ImportBatch(val reason: Reason, val rows: List<ImportRow>) {
    sealed interface Parse {
        data class Ok(val batch: ImportBatch) : Parse

        data class Invalid(val problems: List<ImportProblem>) : Parse
    }

    companion object {
        const val MIN_ROWS = 1
        const val MAX_ROWS = 100

        private val KEYS = setOf("reason", "rows", "csv")

        fun parse(body: JsonObject): Parse {
            val problems = mutableListOf<ImportProblem>()
            body.keys.filter { it !in KEYS }.forEach { problems += ImportProblem(null, it.take(40), "unknown field") }
            val reason = (body["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(Reason::parse)
            if (reason == null) problems += ImportProblem(null, "reason", "must be 3 to ${Reason.MAX_LENGTH} characters of text")

            val rows = rows(body["rows"], body["csv"], problems)
            if (rows != null && rows.size !in MIN_ROWS..MAX_ROWS) {
                problems += ImportProblem(null, if (body["csv"].present()) "csv" else "rows", "must hold $MIN_ROWS to $MAX_ROWS rows, has ${rows.size}")
            }
            return if (problems.isEmpty()) Parse.Ok(ImportBatch(checkNotNull(reason), checkNotNull(rows))) else Parse.Invalid(problems)
        }

        private fun rows(rows: JsonElement?, csv: JsonElement?, problems: MutableList<ImportProblem>): List<ImportRow>? {
            if (rows.present() == csv.present()) {
                problems += ImportProblem(null, "rows", "give either rows or csv")
                return null
            }
            if (csv.present()) {
                val text = (csv as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (text == null) {
                    problems += ImportProblem(null, "csv", "must be text")
                    return null
                }
                return when (val parsed = CsvReader.read(text)) {
                    is CsvParse.Rows -> parsed.rows
                    is CsvParse.Invalid -> {
                        problems += parsed.problems
                        null
                    }
                }
            }
            if (rows !is JsonArray) {
                problems += ImportProblem(null, "rows", "must be a list")
                return null
            }
            var valid = true
            val parsed = rows.mapIndexed { index, element ->
                if (element !is JsonObject) {
                    problems += ImportProblem(index + 1, null, "must be an object")
                    valid = false
                }
                ImportRow((element as? JsonObject) ?: emptyMap())
            }
            return parsed.takeIf { valid }
        }

        private fun JsonElement?.present() = this != null && this !is JsonNull
    }
}
