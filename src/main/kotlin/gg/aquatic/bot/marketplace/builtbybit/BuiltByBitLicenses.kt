package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.PurchaseState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * Reads one license of the BuiltByBit licenses endpoint. The body is untrusted and a wrong date would end or extend a
 * license, so a field that is missing or out of range makes the whole license [read] as null instead of being guessed.
 *
 * NOT_VERIFIED: the unit of `end_date` is not documented; seconds are assumed and a value outside 2014 to 2100 as seconds
 * (a millisecond timestamp, for one) is rejected.
 */
object BuiltByBitLicenses {
    private val EARLIEST_END = Instant.parse("2014-01-01T00:00:00Z").epochSecond
    private val LATEST_END = Instant.parse("2100-01-01T00:00:00Z").epochSecond
    private const val MAX_ID = 9_999_999_999L

    /**
     * A permanent license is [PurchaseState.Active] while `active` is true; one with `active` false reads as
     * [PurchaseState.Absent], the nearest thing BuiltByBit has to a refund signal. A temporary one is active until its `end_date`.
     */
    fun read(element: JsonElement): BuiltByBitLicense? {
        val license = element as? JsonObject ?: return null
        if ((license["content_type"] as? JsonPrimitive)?.content != "resource") return null
        val contentId = id(license["content_id"]) ?: return null
        val buyerId = id(license["buyer_id"]) ?: return null
        val permanent = flag(license["permanent"]) ?: return null
        val active = if ("active" in license) flag(license["active"]) ?: return null else null
        val state = if (permanent) {
            when (active) {
                true -> PurchaseState.Active(null)
                false -> PurchaseState.Absent
                null -> return null
            }
        } else {
            val end = whole(license["end_date"]) ?: return null
            if (end !in EARLIEST_END..LATEST_END) return null
            if (active == false) PurchaseState.Absent else PurchaseState.Active(Instant.ofEpochSecond(end))
        }
        return BuiltByBitLicense(contentId, buyerId, state)
    }

    private fun flag(element: JsonElement?): Boolean? =
        when ((element as? JsonPrimitive)?.takeUnless { it.isString }?.content) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }

    private fun id(element: JsonElement?): Long? = whole(element)?.takeIf { it in 1..MAX_ID }

    private fun whole(element: JsonElement?): Long? =
        (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
}
