package gg.aquatic.bot.api.read

import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewProduct
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/**
 * The wire shape of a review. It is built from [Review] fields that are public by design: no marketplace review reference,
 * buyer id or Discord id exists in the store to leak, and the staff-only fields live in the admin shape.
 */
object ReviewJson {
    private val STARS = 1..5

    /** The fields every review answer carries; [Review.text] is null only for a staff view of a pending or deleted review. */
    internal fun fields(review: Review): MutableMap<String, JsonElement> = linkedMapOf(
        "id" to JsonPrimitive(review.id),
        "product" to (review.product?.let(::product) ?: JsonNull),
        "rating" to (review.rating?.let { JsonPrimitive(it) } ?: JsonNull),
        "text" to (review.text?.let { JsonPrimitive(it) } ?: JsonNull),
        "author" to (review.author?.let { JsonPrimitive(it) } ?: JsonNull),
        "date" to (review.reviewedAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        "origin" to JsonPrimitive(review.origin.name),
        "marketplace" to (review.marketplace?.let { JsonPrimitive(it.name.lowercase()) } ?: JsonNull),
        "verifiedBuyer" to JsonPrimitive(review.verifiedBuyer),
        "sourceUrl" to (review.sourceUrl?.let { JsonPrimitive(it) } ?: JsonNull),
    )

    fun review(review: Review): JsonObject = JsonObject(fields(review))

    fun product(product: ReviewProduct): JsonObject =
        JsonObject(linkedMapOf("slug" to JsonPrimitive(product.slug), "name" to JsonPrimitive(product.name)))

    fun aggregate(aggregate: ReviewAggregate): JsonObject = JsonObject(
        linkedMapOf(
            "count" to JsonPrimitive(aggregate.count),
            "rated" to JsonPrimitive(aggregate.rated),
            "average" to (aggregate.average?.let { JsonUnquotedLiteral(it.toPlainString()) } ?: JsonNull),
            "stars" to JsonObject(STARS.associate { it.toString() to JsonPrimitive(aggregate.stars[it] ?: 0) }),
        ),
    )

    fun reviews(reviews: List<Review>): JsonArray = JsonArray(reviews.map(::review))

    fun cursor(next: String?): JsonElement = next?.let { JsonPrimitive(it) } ?: JsonNull
}
