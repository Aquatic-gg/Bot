package gg.aquatic.bot.reviews.importing

import kotlinx.serialization.json.JsonPrimitive

/** RFC 4180 CSV with a required header line naming the [ImportRow.KEYS] columns; a leading BOM is ignored. */
object CsvReader {
    fun read(csv: String): CsvParse {
        val records = when (val split = split(csv.removePrefix(BOM))) {
            is Split.Failed -> return CsvParse.Invalid(listOf(ImportProblem(null, "csv", split.problem)))
            is Split.Records -> split.records
        }
        if (records.isEmpty()) return CsvParse.Invalid(listOf(ImportProblem(null, "csv", "the header line is missing")))
        val header = records.first().map { it.trim().let { name -> if (name == SOURCE_URL_COLUMN) ImportRow.SOURCE_URL else name } }
        val headerProblems = headerProblems(header)
        if (headerProblems.isNotEmpty()) return CsvParse.Invalid(headerProblems)

        val problems = mutableListOf<ImportProblem>()
        val rows = records.drop(1).mapIndexed { index, cells ->
            if (cells.size != header.size) {
                problems += ImportProblem(index + 1, null, "has ${cells.size} cells, the header has ${header.size}")
            }
            ImportRow(header.zip(cells) { name, cell -> name to JsonPrimitive(cell) }.toMap())
        }
        return if (problems.isEmpty()) CsvParse.Rows(rows) else CsvParse.Invalid(problems)
    }

    private fun headerProblems(header: List<String>): List<ImportProblem> {
        val problems = mutableListOf<ImportProblem>()
        header.filter { it !in ImportRow.KEYS }.distinct().forEach { problems += ImportProblem(null, "csv", "unknown column '${it.take(40)}'") }
        header.groupBy { it }.filter { it.value.size > 1 && it.key in ImportRow.KEYS }
            .forEach { problems += ImportProblem(null, "csv", "column '${it.key}' appears twice") }
        ImportRow.REQUIRED.filter { it !in header }.forEach { problems += ImportProblem(null, "csv", "column '$it' is missing") }
        return problems
    }

    private sealed interface Split {
        data class Records(val records: List<List<String>>) : Split

        data class Failed(val problem: String) : Split
    }

    private fun split(text: String): Split {
        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var closed = false
        var index = 0

        fun endCell() {
            record += cell.toString()
            cell.setLength(0)
            closed = false
        }

        fun endRecord() {
            endCell()
            if (!(record.size == 1 && record[0].isEmpty())) records += record
            record = mutableListOf()
        }

        while (index < text.length) {
            val c = text[index]
            when {
                quoted && c == '"' && text.getOrNull(index + 1) == '"' -> {
                    cell.append('"')
                    index++
                }
                quoted && c == '"' -> {
                    quoted = false
                    closed = true
                }
                quoted -> cell.append(c)
                c == '"' && cell.isEmpty() && !closed -> quoted = true
                c == '"' -> return Split.Failed("a quote inside an unquoted cell on line ${records.size + 1}")
                closed && c != ',' && c != '\r' && c != '\n' -> return Split.Failed("text after a closing quote on line ${records.size + 1}")
                c == ',' -> endCell()
                c == '\r' || c == '\n' -> {
                    if (c == '\r' && text.getOrNull(index + 1) == '\n') index++
                    endRecord()
                }
                else -> cell.append(c)
            }
            index++
        }
        if (quoted) return Split.Failed("a quoted cell is not closed")
        if (cell.isNotEmpty() || record.isNotEmpty() || closed) endRecord()
        return Split.Records(records)
    }

    private const val BOM = "\uFEFF"

    /** The spreadsheet spelling of the `sourceUrl` column. */
    private const val SOURCE_URL_COLUMN = "source_url"
}
