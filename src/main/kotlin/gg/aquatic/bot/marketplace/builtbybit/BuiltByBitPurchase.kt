package gg.aquatic.bot.marketplace.builtbybit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One purchase of a BuiltByBit resource as the purchases endpoint lists it. [externalTid] is the transaction id of the
 * gateway, null when the record has none.
 */
data class BuiltByBitPurchase(val purchaseId: Long, val contentId: Long, val buyerId: Long, val externalTid: String?) {
    companion object {
        private const val MAX_ID = 9_999_999_999L

        /** A record whose ids are missing or out of range reads as null, so the caller fails instead of guessing. */
        fun read(element: JsonElement): BuiltByBitPurchase? {
            val purchase = element as? JsonObject ?: return null
            if ((purchase["content_type"] as? JsonPrimitive)?.content != "resource") return null
            val purchaseId = id(purchase["purchase_id"]) ?: return null
            val contentId = id(purchase["content_id"]) ?: return null
            val buyerId = id(purchase["buyer_id"]) ?: return null
            val tid = (purchase["external_tid"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return BuiltByBitPurchase(purchaseId, contentId, buyerId, tid)
        }

        private fun id(element: JsonElement?): Long? =
            (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it in 1..MAX_ID }
    }
}
