package gg.aquatic.bot.reviews.importing

sealed interface CsvParse {
    data class Rows(val rows: List<ImportRow>) : CsvParse

    data class Invalid(val problems: List<ImportProblem>) : CsvParse
}
