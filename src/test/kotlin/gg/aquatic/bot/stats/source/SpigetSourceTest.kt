package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class SpigetSourceTest {
    private val resource = "https://api.spiget.org/v2/resources/12345?fields=rating,testedVersions"
    private val latest = "https://api.spiget.org/v2/resources/12345/versions/latest?fields=name"
    private val ref = SourceRef.Spiget(12345)

    private fun fetch(fetcher: FakeFetcher) = runBlocking { SpigetSource(fetcher).fetch(ref) }

    @Test
    fun `the fixture answers give version, game versions, rating and reviews`() {
        val fetcher = FakeFetcher().answerFixture(resource, "spiget-resource.json").answerFixture(latest, "spiget-version-latest.json")

        val result = fetch(fetcher)

        assertEquals(
            SourceResult.Ok(MarketSnapshot("4.2.1", listOf("1.20", "1.20.1", "1.21", "1.21.x"), 4.63, 128)),
            result,
        )
        assertEquals(listOf(resource, latest), fetcher.requests.map { it.url })
        assertEquals(setOf("api.spiget.org"), fetcher.requests.flatMap { it.allowedHosts }.toSet())
    }

    @Test
    fun `a resource nobody reviewed has no rating`() {
        val fetcher = FakeFetcher()
            .answerJson(resource, """{"rating":{"count":0,"average":0},"testedVersions":["1.21"]}""")
            .answerJson(latest, """{"name":"1.0"}""")

        assertEquals(SourceResult.Ok(MarketSnapshot("1.0", listOf("1.21"), null, 0)), fetch(fetcher))
    }

    @Test
    fun `a field of the wrong type or out of range is left out while the rest is kept`() {
        val fetcher = FakeFetcher()
            .answerJson(resource, """{"rating":{"count":"many","average":9.9},"testedVersions":"1.21"}""")
            .answerJson(latest, """{"name":"1.0 [hotfix]"}""")

        assertEquals(SourceResult.Ok(MarketSnapshot(null, emptyList(), null, null)), fetch(fetcher))
    }

    @Test
    fun `a missing rating object and an empty version answer read as absent`() {
        val fetcher = FakeFetcher().answerJson(resource, "{}").answerJson(latest, "{}")

        assertEquals(SourceResult.Ok(MarketSnapshot(null, emptyList(), null, null)), fetch(fetcher))
    }

    @Test
    fun `a malformed or truncated body is a failure, not a partial value`() {
        for (body in listOf("", "<html>Bad gateway</html>", """{"rating":{"count":12""", "[1,2]x")) {
            val bad = FakeFetcher().answerJson(resource, body).answerJson(latest, """{"name":"1.0"}""")
            assertEquals(FetchFailures.MALFORMED, fetch(bad), "resource: $body")
            val badVersion = FakeFetcher().answerFixture(resource, "spiget-resource.json").answerJson(latest, body)
            assertEquals(FetchFailures.MALFORMED, fetch(badVersion), "version: $body")
        }
    }

    @Test
    fun `an http error, a timeout and a refusal fail with a short reason and the retry hint`() {
        val rateLimited = FakeFetcher().answer(resource, FetchResult.Status(429, 30.seconds))
        assertEquals(SourceResult.Failed("http 429", 30.seconds), fetch(rateLimited))
        assertEquals(1, rateLimited.requests.size)

        assertEquals(SourceResult.Failed("timeout"), fetch(FakeFetcher().answer(resource, FetchResult.Timeout)))
        assertEquals(SourceResult.Failed("answer too large"), fetch(FakeFetcher().answer(resource, FetchResult.TooLarge)))
        assertEquals(SourceResult.Failed("refused: private address"), fetch(FakeFetcher().answer(resource, FetchResult.Refused("private address"))))

        val versionDown = FakeFetcher().answerFixture(resource, "spiget-resource.json").answer(latest, FetchResult.Status(503, null))
        assertEquals(SourceResult.Failed("http 503"), fetch(versionDown))
    }

    @Test
    fun `another source kind is unavailable and nothing is requested`() {
        val fetcher = FakeFetcher()

        val result = runBlocking { SpigetSource(fetcher).fetch(SourceRef.Modrinth("crates")) }

        assertIs<SourceResult.Unavailable>(result)
        assertEquals(emptyList(), fetcher.requests)
        assertEquals(true, SpigetSource(fetcher).supports(ref))
        assertEquals(false, SpigetSource(fetcher).supports(SourceRef.GitHub("a", "b")))
    }
}
