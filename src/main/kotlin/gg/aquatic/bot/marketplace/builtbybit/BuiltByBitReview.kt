package gg.aquatic.bot.marketplace.builtbybit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

/** One review of a BuiltByBit resource as the reviews endpoint lists it; [message] is untrusted text, empty when the review has none. */
data class BuiltByBitReview(
    val reviewId: Long,
    val resourceId: Long,
    val reviewerId: Long,
    val stars: Int,
    val message: String,
    val createdAt: Long,
) {
    companion object {
        private const val MAX_ID = 9_999_999_999L
        private const val MAX_EPOCH_SECONDS = 253_402_300_799L
        private const val MIN_STARS = 1
        private const val MAX_STARS = 5
        private const val MAX_STARS_TEXT = 8

        /** A record with a missing or out-of-range id, stars or date reads as null, so the caller fails instead of guessing. */
        fun read(element: JsonElement): BuiltByBitReview? {
            val review = element as? JsonObject ?: return null
            val reviewId = id(review["review_id"]) ?: return null
            val resourceId = id(review["resource_id"]) ?: return null
            val reviewerId = id(review["reviewer_id"]) ?: return null
            val stars = stars(review["stars"]) ?: return null
            val message = when (val raw = review["message"]) {
                null, JsonNull -> ""
                is JsonPrimitive -> raw.takeIf { it.isString }?.content ?: return null
                else -> return null
            }
            val createdAt = number(review["created_at"])?.takeIf { it in 0..MAX_EPOCH_SECONDS } ?: return null
            return BuiltByBitReview(reviewId, resourceId, reviewerId, stars, message, createdAt)
        }

        private fun id(element: JsonElement?): Long? = number(element)?.takeIf { it in 1..MAX_ID }

        private fun number(element: JsonElement?): Long? =
            (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

        // 4.0 is a whole number a JSON writer may emit for an integer; 4.5 is not a star count.
        private fun stars(element: JsonElement?): Int? {
            val raw = (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.takeIf { it.length <= MAX_STARS_TEXT } ?: return null
            val value = runCatching { BigDecimal(raw).intValueExact() }.getOrNull() ?: return null
            return value.takeIf { it in MIN_STARS..MAX_STARS }
        }
    }
}
