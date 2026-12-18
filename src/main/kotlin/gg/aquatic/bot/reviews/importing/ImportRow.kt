package gg.aquatic.bot.reviews.importing

import kotlinx.serialization.json.JsonElement

/** One uploaded row as received, before any rule ran: the same shape whether it came from JSON or from a CSV line. */
data class ImportRow(val fields: Map<String, JsonElement>) {
    companion object {
        const val AUTHOR = "author"
        const val TEXT = "text"
        const val PRODUCT = "product"
        const val RATING = "rating"
        const val DATE = "date"
        const val SOURCE_URL = "sourceUrl"

        val REQUIRED = listOf(AUTHOR, TEXT)
        val KEYS = REQUIRED + listOf(PRODUCT, RATING, DATE, SOURCE_URL)
    }
}
