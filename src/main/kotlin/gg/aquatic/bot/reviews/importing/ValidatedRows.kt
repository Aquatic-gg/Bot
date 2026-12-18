package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.reviews.ImportedReview

sealed interface ValidatedRows {
    data class Valid(val reviews: List<ImportedReview>) : ValidatedRows

    data class Invalid(val problems: List<ImportProblem>) : ValidatedRows
}
