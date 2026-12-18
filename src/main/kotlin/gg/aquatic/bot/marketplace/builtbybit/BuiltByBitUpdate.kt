package gg.aquatic.bot.marketplace.builtbybit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One update of a BuiltByBit resource: [title] and [message] (BBCode) are untrusted text, cut to [MAX_TITLE] and
 * [MAX_MESSAGE] characters on read. [postedAt] is epoch seconds.
 *
 * NOT_VERIFIED: the field names `update_id`, `resource_id`, `title`, `message` and `update_date` are assumed from the
 * shape of the other creator endpoints; the documentation is not reachable without a key. See [BuiltByBitUpdateClient].
 */
data class BuiltByBitUpdate(
    val updateId: Long,
    val resourceId: Long,
    val title: String,
    val message: String,
    val postedAt: Long,
) {
    companion object {
        const val MAX_TITLE = 256
        const val MAX_MESSAGE = 64 * 1024
        private const val MAX_ID = 9_999_999_999L
        private const val MAX_EPOCH_SECONDS = 253_402_300_799L

        /** A record with a missing or out-of-range id, date or text reads as null, so the caller fails instead of guessing. */
        fun read(element: JsonElement): BuiltByBitUpdate? {
            val update = element as? JsonObject ?: return null
            val updateId = number(update["update_id"])?.takeIf { it in 1..MAX_ID } ?: return null
            val resourceId = number(update["resource_id"])?.takeIf { it in 1..MAX_ID } ?: return null
            val title = text(update["title"]) ?: return null
            val message = text(update["message"]) ?: return null
            val postedAt = number(update["update_date"])?.takeIf { it in 0..MAX_EPOCH_SECONDS } ?: return null
            return BuiltByBitUpdate(updateId, resourceId, title.take(MAX_TITLE), message.take(MAX_MESSAGE), postedAt)
        }

        internal fun number(element: JsonElement?): Long? =
            (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

        internal fun text(element: JsonElement?): String? =
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
