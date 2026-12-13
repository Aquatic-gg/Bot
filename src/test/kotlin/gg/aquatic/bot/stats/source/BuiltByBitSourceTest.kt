package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The answer shapes here are assumptions (see [BuiltByBitSource]); these tests pin how they are read, not the live API. */
class BuiltByBitSourceTest {
    private val resource = "https://api.builtbybit.com/v1/resources/98765"
    private val latest = "https://api.builtbybit.com/v1/resources/98765/versions/latest"
    private val ref = SourceRef.BuiltByBit(98765)
    private val token = "test-token-not-real"

    private fun fetch(fetcher: FakeFetcher, token: String? = this.token) = runBlocking { BuiltByBitSource(fetcher, token).fetch(ref) }

    @Test
    fun `the fixture answers give version, rating and reviews, sent with the private token`() {
        val fetcher = FakeFetcher().answerFixture(resource, "builtbybit-resource.json").answerFixture(latest, "builtbybit-version-latest.json")

        assertEquals(SourceResult.Ok(MarketSnapshot("3.1.0", emptyList(), 4.5, 57)), fetch(fetcher))
        assertEquals(listOf(resource, latest), fetcher.requests.map { it.url })
        assertEquals(listOf("Private $token", "Private $token"), fetcher.requests.map { it.headers["Authorization"] })
        assertEquals(setOf("api.builtbybit.com"), fetcher.requests.flatMap { it.allowedHosts }.toSet())
    }

    @Test
    fun `an unwrapped answer reads the same and an unreviewed resource has no rating`() {
        val fetcher = FakeFetcher()
            .answerJson(resource, """{"review_count":0,"review_average":0}""")
            .answerJson(latest, """{"name":"1.0.0"}""")

        assertEquals(SourceResult.Ok(MarketSnapshot("1.0.0", emptyList(), null, 0)), fetch(fetcher))
    }

    @Test
    fun `without a token nothing is requested`() {
        val fetcher = FakeFetcher()

        assertEquals(SourceResult.Unavailable("no BuiltByBit token configured"), fetch(fetcher, token = null))
        assertEquals(emptyList(), fetcher.requests)
    }

    @Test
    fun `a field of the wrong type is left out, a malformed body and an http error fail`() {
        val odd = FakeFetcher().answerJson(resource, """{"data":{"review_count":"many","review_average":7}}""").answerJson(latest, """{"data":{}}""")
        assertEquals(SourceResult.Ok(MarketSnapshot(null, emptyList(), null, null)), fetch(odd))

        assertEquals(FetchFailures.MALFORMED, fetch(FakeFetcher().answerJson(resource, "[]").answerJson(latest, "{}")))
        assertEquals(FetchFailures.MALFORMED, fetch(FakeFetcher().answerFixture(resource, "builtbybit-resource.json").answerJson(latest, "<html>")))
        assertEquals(SourceResult.Failed("http 403"), fetch(FakeFetcher().answer(resource, FetchResult.Status(403, null))))
    }

    @Test
    fun `another source kind is unavailable and nothing is requested`() {
        val fetcher = FakeFetcher()

        assertIs<SourceResult.Unavailable>(runBlocking { BuiltByBitSource(fetcher, token).fetch(SourceRef.Spiget(1)) })
        assertEquals(emptyList(), fetcher.requests)
    }
}
