package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import gg.aquatic.bot.stats.source.JsonFields
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock

/**
 * The latest version of a BuiltByBit resource through the stats [Fetcher] (allowlisted host, size cap, timeout, shared pacing).
 *
 * NOT_VERIFIED: the provider's documentation was not reachable when this was written, so the endpoint
 * (`/v1/resources/{id}/versions/latest`), the `Authorization: Private <token>` scheme and the field names (`name`,
 * `release_date`, optionally inside a `data` object) are unconfirmed against the live API. Every read is defensive: a
 * different shape is a failure, never a wrong value. The download endpoint needs the token, so no link of the marketplace is read.
 */
class BuiltByBitVersionReader(
    private val fetcher: Fetcher,
    private val token: String,
    private val clock: Clock = Clock.systemUTC(),
) : VersionReader {
    override suspend fun latest(resourceId: String): VersionRead {
        if (!ID.matches(resourceId)) return VersionRead.Failed("bad_resource")
        return when (val result = fetcher.fetch(request(resourceId, token))) {
            is FetchResult.Ok -> read(result.body)
            is FetchResult.Status -> when (result.code) {
                TOO_MANY_REQUESTS -> VersionRead.RateLimited(BuiltByBitClient.clampRetry(result.retryAfter))
                UNAUTHORIZED, FORBIDDEN -> VersionRead.Failed("unauthorized")
                NOT_FOUND -> VersionRead.Failed("missing")
                else -> VersionRead.Failed("http")
            }
            is FetchResult.Refused -> VersionRead.Failed("refused")
            FetchResult.TooLarge -> VersionRead.Failed("too_large")
            FetchResult.Timeout -> VersionRead.Failed("timeout")
            is FetchResult.Failed -> VersionRead.Failed("request_failed")
        }
    }

    private fun read(body: ByteArray): VersionRead {
        val payload = payload(JsonFields.parse(body)) ?: return VersionRead.Failed(VersionRead.MALFORMED)
        val name = (JsonFields.member(payload, "name") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val released = (JsonFields.member(payload, "release_date") as? JsonPrimitive)?.content?.toLongOrNull()
        return VersionRead.of(name, released, clock.instant())
    }

    companion object {
        private const val HOST = "api.builtbybit.com"
        private const val TOO_MANY_REQUESTS = 429
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val MAX_BYTES = 64 * 1024
        private val ID = Regex("[1-9][0-9]{0,9}")

        /** The only hosts the version read may contact. */
        val HOSTS = setOf(HOST)

        /** The `versions/latest` request of [resourceId]; the token goes in the header only and never in a log line. */
        fun request(resourceId: String, token: String) = FetchRequest(
            "https://$HOST/v1/resources/$resourceId/versions/latest",
            HOSTS,
            maxBytes = MAX_BYTES,
            headers = mapOf("Authorization" to "Private $token"),
        )

        /** The `data` object when the answer is wrapped in one, otherwise the answer itself; null when it is no object. */
        fun payload(body: JsonElement?): JsonObject? {
            if (body !is JsonObject) return null
            return (body["data"] as? JsonObject) ?: body
        }
    }
}
