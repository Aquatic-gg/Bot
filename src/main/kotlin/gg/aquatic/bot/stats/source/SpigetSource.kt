package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher

/**
 * SpigotMC through the Spiget API: the resource gives the rating and tested game versions, its latest version entry the
 * version name. Both requests must succeed, so a half answer never replaces a stored value.
 */
class SpigetSource(private val fetcher: Fetcher) : StatsSource {
    override fun supports(ref: SourceRef) = ref is SourceRef.Spiget

    override suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot> {
        if (ref !is SourceRef.Spiget) return SourceResult.Unavailable("not a SpigotMC resource")
        val resource = when (val result = fetcher.fetch(request("$BASE/${ref.resourceId}?fields=rating,testedVersions"))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val details = JsonFields.parse(resource.body) ?: return FetchFailures.MALFORMED
        val latest = when (val result = fetcher.fetch(request("$BASE/${ref.resourceId}/versions/latest?fields=name"))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val version = JsonFields.parse(latest.body) ?: return FetchFailures.MALFORMED
        val reviews = JsonFields.count(JsonFields.member(details, "rating", "count"))
        val average = JsonFields.rating(JsonFields.member(details, "rating", "average"))
        return SourceResult.Ok(
            MarketSnapshot(
                version = JsonFields.version(JsonFields.member(version, "name")),
                mcVersions = JsonFields.mcVersions(JsonFields.member(details, "testedVersions")),
                // A resource nobody reviewed reports an average of 0, which is not a rating.
                rating = average.takeIf { reviews != null && reviews > 0 },
                reviews = reviews,
            ),
        )
    }

    private fun request(url: String) = FetchRequest(url, HOSTS)

    private companion object {
        const val HOST = "api.spiget.org"
        const val BASE = "https://$HOST/v2/resources"
        val HOSTS = setOf(HOST)
    }
}
