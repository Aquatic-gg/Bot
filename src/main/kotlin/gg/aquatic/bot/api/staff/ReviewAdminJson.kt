package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.read.ReviewJson
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.importing.ImportProblem
import gg.aquatic.bot.reviews.importing.ReviewImportResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The wire shapes of the staff review routes: the public review fields plus what moderation needs, never a buyer id. */
internal object ReviewAdminJson {
    /** The most problems an upload answer lists, so a hostile upload cannot make the answer large. */
    const val MAX_PROBLEMS = 100

    fun review(review: Review): JsonObject {
        val fields = ReviewJson.fields(review)
        fields["state"] = JsonPrimitive(review.state.name)
        fields["moderation"] = review.moderation?.let { mark ->
            JsonObject(
                linkedMapOf(
                    "at" to JsonPrimitive(mark.at.toString()),
                    "userId" to (mark.userId?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                    "reason" to JsonPrimitive(mark.reason),
                ),
            )
        } ?: JsonNull
        fields["delisted"] = JsonPrimitive(review.delisted)
        fields["contentPending"] = JsonPrimitive(review.contentPending)
        fields["firstSeenAt"] = JsonPrimitive(review.firstSeenAt.toString())
        return JsonObject(fields)
    }

    fun page(page: ReviewPage): JsonObject = JsonObject(
        linkedMapOf(
            "reviews" to JsonArray(page.reviews.map(::review)),
            "nextCursor" to ReviewJson.cursor(page.next?.encode()),
        ),
    )

    fun deleted(id: Long, already: Boolean): JsonObject = JsonObject(
        linkedMapOf(
            "id" to JsonPrimitive(id),
            "state" to JsonPrimitive(ReviewState.DELETED.name),
            "alreadyDeleted" to JsonPrimitive(already),
        ),
    )

    fun imported(rows: List<ReviewImportResult.Row>): JsonObject = JsonObject(
        mapOf(
            "rows" to JsonArray(
                rows.map {
                    JsonObject(
                        linkedMapOf(
                            "row" to JsonPrimitive(it.row),
                            "status" to JsonPrimitive(it.status.name.lowercase()),
                            "id" to JsonPrimitive(it.reviewId),
                        ),
                    )
                },
            ),
        ),
    )

    fun invalidRows(problems: List<ImportProblem>): JsonObject = JsonObject(
        linkedMapOf(
            "error" to JsonPrimitive("invalid_rows"),
            "problems" to JsonArray(problems.take(MAX_PROBLEMS).map(::problem)),
        ),
    )

    private fun problem(problem: ImportProblem): JsonElement = JsonObject(
        linkedMapOf(
            "row" to (problem.row?.let { JsonPrimitive(it) } ?: JsonNull),
            "field" to (problem.field?.let { JsonPrimitive(it) } ?: JsonNull),
            "problem" to JsonPrimitive(problem.problem),
        ),
    )
}
