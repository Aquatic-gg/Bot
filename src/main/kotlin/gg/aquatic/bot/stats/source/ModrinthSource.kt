package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Modrinth: the project gives the game versions, the newest of its versions the version number. Modrinth has no
 * ratings, so rating and reviews stay null. Both requests must succeed, so a half answer never replaces a stored value.
 * A release is preferred to a beta or alpha; a project that only has those reports the newest of them.
 */
class ModrinthSource(private val fetcher: Fetcher) : StatsSource {
    override fun supports(ref: SourceRef) = ref is SourceRef.Modrinth

    override suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot> {
        if (ref !is SourceRef.Modrinth) return SourceResult.Unavailable("not a Modrinth project")
        val project = when (val result = fetcher.fetch(FetchRequest("$BASE/${ref.slug}", HOSTS))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val details = JsonFields.parse(project.body) ?: return FetchFailures.MALFORMED
        // The changelogs are the bulk of this list and are not wanted.
        val listUrl = "$BASE/${ref.slug}/version?include_changelog=false"
        val versions = when (val result = fetcher.fetch(FetchRequest(listUrl, HOSTS, maxBytes = LIST_MAX_BYTES))) {
            is FetchResult.Ok -> result
            else -> return FetchFailures.of(result)
        }
        val list = JsonFields.array(JsonFields.parse(versions.body)) ?: return FetchFailures.MALFORMED
        return SourceResult.Ok(
            MarketSnapshot(
                version = newest(list)?.let { JsonFields.version(JsonFields.member(it, "version_number")) },
                mcVersions = JsonFields.mcVersions(JsonFields.member(details, "game_versions")),
                rating = null,
                reviews = null,
            ),
        )
    }

    private fun newest(versions: List<JsonElement>): JsonElement? {
        val dated = versions.mapNotNull { version -> published(version)?.let { version to it } }
        val releases = dated.filter { (version, _) -> text(JsonFields.member(version, "version_type")) == "release" }
        return (releases.ifEmpty { dated }).maxByOrNull { it.second }?.first
    }

    private fun published(version: JsonElement): Instant? = try {
        text(JsonFields.member(version, "date_published"))?.let(Instant::parse)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private companion object {
        const val HOST = "api.modrinth.com"
        const val BASE = "https://$HOST/v2/project"
        const val LIST_MAX_BYTES = 512 * 1024
        val HOSTS = setOf(HOST)
    }
}
