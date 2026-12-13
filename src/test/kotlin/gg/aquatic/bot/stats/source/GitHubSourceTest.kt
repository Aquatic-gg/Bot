package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class GitHubSourceTest {
    private val url = "https://api.github.com/repos/aquatic-gg/crates/releases/latest"
    private val ref = SourceRef.GitHub("aquatic-gg", "crates")

    private fun fetch(fetcher: FakeFetcher, token: String? = null) = runBlocking { GitHubSource(fetcher, token).fetch(ref) }

    @Test
    fun `the tag of the latest release is the version and nothing else is reported`() {
        val fetcher = FakeFetcher().answerFixture(url, "github-release-latest.json")

        assertEquals(SourceResult.Ok(MarketSnapshot("v2.4.0", emptyList(), null, null)), fetch(fetcher))
        val request = fetcher.requests.single()
        assertEquals(setOf("api.github.com"), request.allowedHosts)
        assertEquals("application/vnd.github+json", request.headers["Accept"])
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `a configured token is sent as a bearer and stays out of the request's text`() {
        val fetcher = FakeFetcher().answerFixture(url, "github-release-latest.json")

        fetch(fetcher, token = "test-token-not-real")

        val request = fetcher.requests.single()
        assertEquals("Bearer test-token-not-real", request.headers["Authorization"])
        assertEquals(false, "test-token-not-real" in request.toString())
    }

    @Test
    fun `a repository without a release is unavailable, any other status a failure with the retry hint`() {
        assertEquals(SourceResult.Unavailable("no release"), fetch(FakeFetcher().answer(url, FetchResult.Status(404, null))))
        assertEquals(SourceResult.Failed("http 403", 90.seconds), fetch(FakeFetcher().answer(url, FetchResult.Status(403, 90.seconds))))
        assertEquals(SourceResult.Failed("timeout"), fetch(FakeFetcher().answer(url, FetchResult.Timeout)))
    }

    @Test
    fun `a malformed body is a failure and a tag that is not a version reads as absent`() {
        assertEquals(FetchFailures.MALFORMED, fetch(FakeFetcher().answerJson(url, """{"tag_name":""")))
        assertEquals(SourceResult.Ok(MarketSnapshot(null, emptyList(), null, null)), fetch(FakeFetcher().answerJson(url, """{"tag_name":"release 1 <@everyone>"}""")))
        assertEquals(SourceResult.Ok(MarketSnapshot(null, emptyList(), null, null)), fetch(FakeFetcher().answerJson(url, """{"tag_name":12}""")))
    }

    @Test
    fun `another source kind is unavailable and nothing is requested`() {
        val fetcher = FakeFetcher()

        assertIs<SourceResult.Unavailable>(runBlocking { GitHubSource(fetcher).fetch(SourceRef.Spiget(1)) })
        assertEquals(emptyList(), fetcher.requests)
    }
}
