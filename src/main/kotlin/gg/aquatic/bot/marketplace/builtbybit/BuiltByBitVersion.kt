package gg.aquatic.bot.marketplace.builtbybit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * One released version of a BuiltByBit resource; [name] is untrusted, 1 to [MAX_NAME] characters. [releasedAt] is epoch seconds.
 *
 * NOT_VERIFIED: the field names `version_id`, `resource_id`, `name` and `release_date` are assumed, see [BuiltByBitUpdateClient].
 */
data class BuiltByBitVersion(
    val versionId: Long,
    val resourceId: Long,
    val name: String,
    val releasedAt: Long,
) {
    companion object {
        const val MAX_NAME = 64
        private const val MAX_ID = 9_999_999_999L
        private const val MAX_EPOCH_SECONDS = 253_402_300_799L

        fun read(element: JsonElement): BuiltByBitVersion? {
            val version = element as? JsonObject ?: return null
            val versionId = BuiltByBitUpdate.number(version["version_id"])?.takeIf { it in 1..MAX_ID } ?: return null
            val resourceId = BuiltByBitUpdate.number(version["resource_id"])?.takeIf { it in 1..MAX_ID } ?: return null
            val name = BuiltByBitUpdate.text(version["name"])?.trim()?.takeIf { it.length in 1..MAX_NAME } ?: return null
            val releasedAt = BuiltByBitUpdate.number(version["release_date"])?.takeIf { it in 0..MAX_EPOCH_SECONDS } ?: return null
            return BuiltByBitVersion(versionId, resourceId, name, releasedAt)
        }
    }
}
