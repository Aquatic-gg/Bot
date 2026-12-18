package gg.aquatic.bot.reviews.importing

/** What is wrong with an upload; [row] is 1-based among the data rows, null for the batch as a whole. */
data class ImportProblem(val row: Int?, val field: String?, val problem: String)
