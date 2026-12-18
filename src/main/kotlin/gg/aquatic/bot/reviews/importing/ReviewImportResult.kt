package gg.aquatic.bot.reviews.importing

sealed interface ReviewImportResult {
    /** Every row was valid; [rows] has one entry per uploaded row, in order. */
    data class Imported(val rows: List<Row>) : ReviewImportResult

    /** Nothing was written. */
    data class InvalidRows(val problems: List<ImportProblem>) : ReviewImportResult

    /** [status] is `created` for a new review, `existing` when the same upload was stored before, `deleted` when staff deleted it since. */
    data class Row(val row: Int, val status: Status, val reviewId: Long)

    enum class Status { CREATED, EXISTING, DELETED }
}
