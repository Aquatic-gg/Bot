package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class BuiltByBitClientTest {
    private val token = "test-token-not-real"
    private val base = "https://api.builtbybit.com/v2/resources/creator/licenses?resource_ids%5B%5D=42&buyer_ids%5B%5D=7&buyer_ids%5B%5D=8"

    private fun url(page: Int) = "$base&page=$page&per_page=100"

    private fun licenses(fetcher: FakeFetcher) =
        runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L), listOf(8L, 7L)) }

    private fun page(max: Int, vararg buyers: Int) = """{"result":"success","data":{"licenses":[${
        buyers.joinToString(",") { """{"content_id":42,"buyer_id":$it,"permanent":true,"active":true}""" }
    }],"stats":{"total":${buyers.size},"page":1,"per_page":100,"max_page":$max}}}"""

    @Test
    fun `every page is read, so a buyer on a later page is not reported missing`() {
        val fetcher = FakeFetcher()
            .answerJson(url(1), page(3, 7))
            .answerJson(url(2), page(3, 8))
            .answerJson(url(3), page(3, 9))

        val result = licenses(fetcher)

        assertEquals(listOf(7L, 8L, 9L), assertIs<ProviderResult.Ok<List<BuiltByBitLicense>>>(result).value.map { it.buyerId })
        assertEquals(listOf(url(1), url(2), url(3)), fetcher.requests.map { it.url })
        assertTrue(assertIs<ProviderResult.Ok<List<BuiltByBitLicense>>>(result).value.all { it.state == PurchaseState.Active(null) })
    }

    @Test
    fun `a list of more pages than the cap fails instead of answering with a part`() {
        val fetcher = FakeFetcher().answerJson(url(1), page(BuiltByBitClient.MAX_PAGES + 1, 7))

        assertEquals(ProviderResult.Failed("too many pages"), licenses(fetcher))
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `an api error, a server error and a broken body fail and are never an empty list`() {
        assertEquals(ProviderResult.Failed("api error rate_limited"), licenses(FakeFetcher().answerJson(url(1), """{"result":"error","error":{"code":"rate_limited","message":"<secret body>"}}""")))
        assertEquals(ProviderResult.Failed("http 500"), licenses(FakeFetcher().answer(url(1), FetchResult.Status(500, null))))
        assertEquals(ProviderResult.Failed("malformed body"), licenses(FakeFetcher().answerJson(url(1), "{broken")))
        assertEquals(ProviderResult.Failed("malformed body"), licenses(FakeFetcher().answerJson(url(1), """{"result":"success","data":{}}""")))
        assertEquals(ProviderResult.Failed("malformed license"), licenses(FakeFetcher().answerJson(url(1), """{"data":{"licenses":[{"content_id":42}],"stats":{"max_page":1}}}""")))
        assertEquals(ProviderResult.Failed("unauthorized"), licenses(FakeFetcher().answer(url(1), FetchResult.Status(403, null))))
        assertEquals(ProviderResult.Failed("timeout"), licenses(FakeFetcher().answer(url(1), FetchResult.Timeout)))
    }

    @Test
    fun `a rate limit carries the clamped wait and no request follows`() {
        val fetcher = FakeFetcher().answer(url(1), FetchResult.Status(429, 5000.seconds))

        assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(5)), licenses(fetcher))
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `the wait is a minute without a hint, milliseconds above an hour and never over fifteen minutes or under a second`() {
        assertEquals(Duration.ofSeconds(60), BuiltByBitClient.clampRetry(null))
        assertEquals(Duration.ofSeconds(5), BuiltByBitClient.clampRetry(5000.seconds))
        assertEquals(Duration.ofMinutes(15), BuiltByBitClient.clampRetry(1_000_000_000.seconds))
        assertEquals(Duration.ofMinutes(15), BuiltByBitClient.clampRetry(3600.seconds))
        assertEquals(Duration.ofSeconds(1), BuiltByBitClient.clampRetry(0.seconds))
    }

    @Test
    fun `the token goes in the authorization header with its scheme and nowhere else`() {
        val fetcher = FakeFetcher().answerJson(url(1), page(1, 7))
        val client = BuiltByBitClient(fetcher, token)

        runBlocking { client.licenses(listOf(42L), listOf(8L, 7L)) }

        val request = fetcher.requests.single()
        assertEquals("Private $token", request.headers["Authorization"])
        assertEquals(setOf("api.builtbybit.com"), request.allowedHosts)
        assertFalse(client.toString().contains(token))
        assertFalse(request.toString().contains(token))
    }

    @Test
    fun `purchases are read with the transaction in the query, and a transaction that could alter the query is never sent`() {
        val url = "https://api.builtbybit.com/v2/resources/creator/purchases?resource_ids%5B%5D=42&buyer_ids%5B%5D=7&external_tids%5B%5D=TX-1&page=1&per_page=100"
        val fetcher = FakeFetcher().answerJson(
            url,
            """{"data":{"purchases":[{"purchase_id":9,"content_id":42,"buyer_id":7,"external_tid":"TX-1"}],"stats":{"max_page":1}}}""",
        )
        val client = BuiltByBitClient(fetcher, token)

        val result = runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("TX-1")) }

        assertEquals(listOf(BuiltByBitPurchase(9, 42, 7, "TX-1")), assertIs<ProviderResult.Ok<List<BuiltByBitPurchase>>>(result).value)
        assertIs<ProviderResult.Failed>(runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("a&buyer_ids[]=8")) })
        assertIs<ProviderResult.Failed>(runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("x".repeat(65))) })
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `a query that names nobody is not sent, since it would list every buyer`() {
        val fetcher = FakeFetcher()

        assertIs<ProviderResult.Failed>(runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L), emptyList()) })
        assertIs<ProviderResult.Failed>(runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L), listOf(-1L)) })
        assertEquals(emptyList(), fetcher.requests)
    }
}
