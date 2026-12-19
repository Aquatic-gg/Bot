package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class BuiltByBitReviewLookupTest {
    private val url = "https://api.builtbybit.com/v2/resources/creator/reviews?resource_ids=5&page=1&per_page=100"
    private val body = """
        {"result":"success","data":{"reviews":[
          {"review_id":1,"resource_id":5,"reviewer_id":7,"stars":5,"message":"great","created_at":1700000000}
        ],"stats":{"page":1,"total":1,"per_page":100,"max_page":1}}}
    """.trimIndent()

    private fun lookup(fetcher: FakeFetcher, refs: Set<String>) =
        runBlocking { BuiltByBitReviewLookup(BuiltByBitClient(fetcher, "token")).hasReview(5L, refs) }

    @Test
    fun `a review by one of the buyers is found and another buyer is not`() {
        assertEquals(ProviderResult.Ok(true), lookup(FakeFetcher().answerJson(url, body), setOf("7")))
        assertEquals(ProviderResult.Ok(true), lookup(FakeFetcher().answerJson(url, body), setOf("8", "7")))
        assertEquals(ProviderResult.Ok(false), lookup(FakeFetcher().answerJson(url, body), setOf("8")))
    }

    @Test
    fun `a rate limit and a failed request are never an absent review`() {
        assertEquals(
            ProviderResult.RateLimited(Duration.ofSeconds(5)),
            lookup(FakeFetcher().answer(url, FetchResult.Status(429, 5.seconds)), setOf("7")),
        )
        assertIs<ProviderResult.Failed>(lookup(FakeFetcher().answer(url, FetchResult.Failed("boom")), setOf("7")))
        assertIs<ProviderResult.Failed>(lookup(FakeFetcher().answerJson(url, "not json"), setOf("7")))
    }

    @Test
    fun `no buyer means no request`() {
        val fetcher = FakeFetcher()

        assertIs<ProviderResult.Failed>(lookup(fetcher, emptySet()))
        assertEquals(emptyList(), fetcher.requests)
    }
}
