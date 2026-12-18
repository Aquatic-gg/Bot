package gg.aquatic.bot.stats.source

import gg.aquatic.bot.marketplace.version.BuiltByBitVersionReader
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import kotlinx.serialization.json.JsonElement

/**
 * BuiltByBit through its API, which needs a private token ([token], read from the environment by the caller): without
 * one the source is unavailable and nothing is requested.
 *
 * NOT_VERIFIED: the provider's documentation was not reachable when this was written, so the endpoints
 * (`/v1/resources/{id}` and `/v1/resources/{id}/versions/latest`), the `Authorization: Private <token>` scheme and the
 * field names (`review_count`, `review_average`, `name`, optionally inside a `data` object) follow the plan and are
 * unconfirmed against the live API. Every read is defensive, so a different shape gives absent values, not wrong ones.
 */
class BuiltByBitSource(private val fetcher: Fetcher, private val token: String?) : StatsSource {
    override fun supports(ref: SourceRef) = ref is SourceRef.BuiltByBit

    override suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot> {
        if (ref !is SourceRef.BuiltByBit) return SourceResult.Unavailable("not a BuiltByBit resource")
        val key = token ?: return SourceResult.Unavailable("no BuiltByBit token configured")
        val headers = mapOf("Authorization" to "Private $key")
        val resource = when (val result = fetcher.fetch(FetchRequest("$BASE/${ref.resourceId}", HOSTS, headers = headers))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val details = payload(JsonFields.parse(resource.body)) ?: return FetchFailures.MALFORMED
        val latest = when (val result = fetcher.fetch(BuiltByBitVersionReader.request(ref.resourceId.toString(), key))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val version = BuiltByBitVersionReader.payload(JsonFields.parse(latest.body)) ?: return FetchFailures.MALFORMED
        val reviews = JsonFields.count(JsonFields.member(details, "review_count"))
        val average = JsonFields.rating(JsonFields.member(details, "review_average"))
        return SourceResult.Ok(
            MarketSnapshot(
                version = JsonFields.version(JsonFields.member(version, "name")),
                mcVersions = emptyList(),
                rating = average.takeIf { reviews != null && reviews > 0 },
                reviews = reviews,
            ),
        )
    }

    private fun payload(body: JsonElement?): JsonElement? = BuiltByBitVersionReader.payload(body)

    private companion object {
        const val HOST = "api.builtbybit.com"
        const val BASE = "https://$HOST/v1/resources"
        val HOSTS = setOf(HOST)
    }
}
