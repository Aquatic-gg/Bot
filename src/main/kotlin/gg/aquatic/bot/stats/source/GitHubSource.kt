package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher

/**
 * The tag of a repository's latest published release. GitHub has no ratings or game versions, so only the version is
 * reported. Without a [token] the quota is small (60 an hour per address), which the fetcher's host pause and the
 * refresh interval keep clear of; the token, when set, is sent to api.github.com only and never logged.
 */
class GitHubSource(private val fetcher: Fetcher, private val token: String? = null) : StatsSource {
    override fun supports(ref: SourceRef) = ref is SourceRef.GitHub

    override suspend fun fetch(ref: SourceRef): SourceResult<MarketSnapshot> {
        if (ref !is SourceRef.GitHub) return SourceResult.Unavailable("not a GitHub repository")
        val url = "https://$HOST/repos/${ref.owner}/${ref.repo}/releases/latest"
        val release = when (val result = fetcher.fetch(FetchRequest(url, HOSTS, headers = headers()))) {
            is FetchResult.Ok -> result
            // The latest-release endpoint answers 404 for a repository that has no published release yet.
            is FetchResult.Status -> return if (result.code == NOT_FOUND) SourceResult.Unavailable("no release") else FetchFailures.of(result)
            else -> return FetchFailures.of(result)
        }
        val body = JsonFields.parse(release.body) ?: return FetchFailures.MALFORMED
        return SourceResult.Ok(MarketSnapshot(JsonFields.version(JsonFields.member(body, "tag_name")), emptyList(), null, null))
    }

    private fun headers(): Map<String, String> = buildMap {
        put("Accept", "application/vnd.github+json")
        put("X-GitHub-Api-Version", API_VERSION)
        token?.let { put("Authorization", "Bearer $it") }
    }

    private companion object {
        const val HOST = "api.github.com"
        const val API_VERSION = "2022-11-28"
        const val NOT_FOUND = 404
        val HOSTS = setOf(HOST)
    }
}
