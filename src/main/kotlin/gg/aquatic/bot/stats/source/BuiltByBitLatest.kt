package gg.aquatic.bot.stats.source

import gg.aquatic.bot.config.MarketplaceConfig
import gg.aquatic.bot.stats.fetch.FetchRequest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The BuiltByBit `versions/latest` request and answer shape, shared by the stats source and the version reader so neither
 * depends on the other. The answer is a handful of fields, so it is read with a 64 KiB cap, a quarter of the stats default.
 */
object BuiltByBitLatest {
    private const val HOST = "api.builtbybit.com"
    private const val MAX_BYTES = 64 * 1024

    /** The only hosts a BuiltByBit read may contact. */
    val HOSTS = setOf(HOST)

    /** The `versions/latest` request of [resourceId]; the token goes in the header only and never in a log line. */
    fun request(resourceId: String, token: String, scheme: String = MarketplaceConfig.DEFAULT_AUTH_SCHEME) = FetchRequest(
        "https://$HOST/v1/resources/$resourceId/versions/latest",
        HOSTS,
        maxBytes = MAX_BYTES,
        headers = mapOf("Authorization" to "$scheme $token"),
    )

    /** The `data` object when the answer is wrapped in one, otherwise the answer itself; null when it is no object. */
    fun payload(body: JsonElement?): JsonObject? {
        if (body !is JsonObject) return null
        return (body["data"] as? JsonObject) ?: body
    }
}
