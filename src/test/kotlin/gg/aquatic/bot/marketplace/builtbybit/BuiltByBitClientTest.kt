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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class BuiltByBitClientTest {
    private val token = "test-token-not-real"
    private val base = "https://api.builtbybit.com/v2/resources/creator/licenses?resource_ids=42&buyer_ids=7,8"

    private fun url(page: Int) = "$base&page=$page&per_page=100"

    private fun licenses(fetcher: FakeFetcher) =
        runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L, 42L), listOf(8L, 7L, 8L)) }

    private fun page(max: Int, buyer: Int, page: Int = 1) = """{"result":"success","data":{
        "licenses":[{"content_type":"resource","content_id":42,"buyer_id":$buyer,"permanent":1,"active":true}],
        "stats":{"total":$max,"page":$page,"per_page":1,"max_page":$max}}}"""

    @Test
    fun `every page is read so a buyer on a later page is not reported missing`() {
        val fetcher = FakeFetcher()
            .answerJson(url(1), page(2, 7))
            .answerJson(url(2), page(2, 8, 2))

        val result = assertIs<ProviderResult.Ok<List<BuiltByBitLicense>>>(licenses(fetcher))

        assertEquals(listOf(7L, 8L), result.value.map { it.buyerId })
        assertEquals(listOf(url(1), url(2)), fetcher.requests.map { it.url })
        assertTrue(result.value.all { it.state == PurchaseState.Active(null) })
    }

    @Test
    fun `a repeated page or a changing result set invalidates the first page`() {
        for (next in listOf(page(3, 8, 1), page(2, 8, 2), page(4, 8, 2), page(3, 8, 2).replace("\"total\":3", "\"total\":2"))) {
            val fetcher = FakeFetcher().answerJson(url(1), page(3, 7)).answerJson(url(2), next)
            assertIs<ProviderResult.Failed>(licenses(fetcher))
            assertEquals(2, fetcher.requests.size)
        }
    }

    @Test
    fun `a replayed license on an advancing page cannot hide another buyer`() {
        val fetcher = FakeFetcher().answerJson(url(1), page(2, 7)).answerJson(url(2), page(2, 7, 2))
        assertEquals(ProviderResult.Failed("malformed license", unreadable = true), licenses(fetcher))
    }

    @Test
    fun `licenses with different start dates for the same payment remain distinct`() {
        fun license(number: Int, start: Long) = page(2, 7, number)
            .replace("\"active\":true", "\"active\":true,\"purchase_id\":9,\"start_date\":$start")
        val fetcher = FakeFetcher()
            .answerJson(url(1), license(1, 1700000000))
            .answerJson(url(2), license(2, 1700000001))
        val result = assertIs<ProviderResult.Ok<List<BuiltByBitLicense>>>(licenses(fetcher))
        assertEquals(listOf(7L, 7L), result.value.map { it.buyerId })
    }

    @Test
    fun `a purchase id repeated with a different transaction on one page invalidates the response`() {
        val url = "https://api.builtbybit.com/v2/resources/creator/purchases?resource_ids=42&buyer_ids=7&external_tids=A,B&page=1&per_page=100"
        fun purchase(tid: String) = """{"purchase_id":9,"content_type":"resource","content_id":42,"buyer_id":7,"external_tid":"$tid"}"""
        val body = """{"result":"success","data":{"purchases":[${purchase("A")},${purchase("B")}],
            "stats":{"page":1,"per_page":100,"total":2,"max_page":1}}}"""
        val client = BuiltByBitClient(FakeFetcher().answerJson(url, body), token)
        val result = runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("A", "B")) }
        assertEquals(ProviderResult.Failed("malformed purchase", unreadable = true), result)
    }

    @Test
    fun `a repeated review id with an edited message invalidates the response`() {
        val url = "https://api.builtbybit.com/v2/resources/creator/reviews?resource_ids=42&page=1&per_page=100"
        fun review(text: String) = """{"review_id":1,"resource_id":42,"reviewer_id":7,"stars":5,"message":"$text","created_at":1700000000}"""
        val body = """{"result":"success","data":{"reviews":[${review("first")},${review("edited")}],
            "stats":{"page":1,"per_page":100,"total":2,"max_page":1}}}"""
        val client = BuiltByBitClient(FakeFetcher().answerJson(url, body), token)
        assertEquals(ProviderResult.Failed("malformed review", unreadable = true), runBlocking { client.reviews(42L) })
    }

    @Test
    fun `a fractional total cannot round to a complete page`() {
        val body = page(1, 7).replace("\"total\":1", "\"total\":1.00000000000000001")
        assertEquals(ProviderResult.Failed("inconsistent pagination", unreadable = true), licenses(FakeFetcher().answerJson(url(1), body)))
    }

    @Test
    fun `a tiny total cannot underflow to an empty result`() {
        val body = """{"result":"success","data":{"licenses":[],"stats":{"page":1,"per_page":1,"total":1e-500,"max_page":0}}}"""
        assertEquals(ProviderResult.Failed("inconsistent pagination", unreadable = true), licenses(FakeFetcher().answerJson(url(1), body)))
    }

    @Test
    fun `an error body with a rate limit code pauses like a 429 and any other code fails`() {
        val body = """{"result":"error","error":{"code":"RateLimitExceededError","message":"<secret body>"}}"""
        assertEquals(ProviderResult.RateLimited(java.time.Duration.ofSeconds(60)), licenses(FakeFetcher().answerJson(url(1), body)))
        assertEquals(
            ProviderResult.Failed("api error"),
            licenses(FakeFetcher().answerJson(url(1), """{"result":"error","error":{"code":"OtherError"}}""")),
        )
    }

    @Test
    fun `an upstream transaction identifier in the error code stays out of the failure reason`() {
        val body = """{"result":"error","error":{"code":"TX-789654"}}"""
        assertEquals(ProviderResult.Failed("api error"), licenses(FakeFetcher().answerJson(url(1), body)))
    }

    @Test
    fun `an unrequested buyer on a later page invalidates the first page`() {
        val fetcher = FakeFetcher().answerJson(url(1), page(2, 7)).answerJson(url(2), page(2, 9, 2))
        assertEquals(ProviderResult.Failed("malformed license", unreadable = true), licenses(fetcher))
    }


    @Test
    fun `a list of more pages than the cap fails instead of answering with a part`() {
        val fetcher = FakeFetcher().answerJson(url(1), page(BuiltByBitClient.MAX_PAGES + 1, 7))

        assertEquals(ProviderResult.Failed("too many pages", unreadable = true), licenses(fetcher))
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `the rate_limited error code pauses and is never an empty list`() {
        assertEquals(ProviderResult.RateLimited(java.time.Duration.ofSeconds(60)), licenses(FakeFetcher().answerJson(url(1), """{"result":"error","error":{"code":"rate_limited","message":"<secret body>"}}""")))
    }

    @Test
    fun `an api error, a server error and a broken body fail and are never an empty list`() {
        assertEquals(ProviderResult.Failed("api error"), licenses(FakeFetcher().answerJson(url(1), """{"result":"error","error":{"code":"unknown_code"}}""")))
        assertEquals(ProviderResult.Failed("http 500"), licenses(FakeFetcher().answer(url(1), FetchResult.Status(500, null))))
        assertEquals(ProviderResult.Failed("malformed body"), licenses(FakeFetcher().answerJson(url(1), "{broken")))
        assertEquals(ProviderResult.Failed("malformed body"), licenses(FakeFetcher().answerJson(url(1), """{"result":"success","data":{}}""")))
        assertEquals(ProviderResult.Failed("malformed license", unreadable = true), licenses(FakeFetcher().answerJson(url(1), """{"result":"success","data":{"licenses":[{"content_id":42}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}""")))
        assertEquals(ProviderResult.Failed("unauthorized"), licenses(FakeFetcher().answer(url(1), FetchResult.Status(403, null))))
        assertEquals(ProviderResult.Failed("timeout"), licenses(FakeFetcher().answer(url(1), FetchResult.Timeout)))
    }

    private val probeUrl = "https://api.builtbybit.com/v2/resources/creator/licenses?resource_ids=42&page=1&per_page=1"

    private fun probe(fetcher: FakeFetcher) = runBlocking { BuiltByBitClient(fetcher, token).probe(42L) }

    private fun probeBody(resource: Int?, total: Int, perPage: Int = 1, maxPage: Int = total, rows: Int = if (resource == null) 0 else 1) =
        """{"result":"success","data":{"licenses":[${(1..rows).joinToString(",") { """{"content_type":"resource","content_id":$resource,"buyer_id":7,"permanent":1,"active":true}""" }}],
        "stats":{"total":$total,"page":1,"per_page":$perPage,"max_page":$maxPage}}}"""

    @Test
    fun `a probe proves a resource only by a license of that resource`() {
        val live = FakeFetcher().answerJson(probeUrl, probeBody(42, 526))
        assertEquals(ProviderResult.Ok(7L), probe(live))
        assertEquals(listOf(probeUrl), live.requests.map { it.url })
        assertEquals(ProviderResult.Ok(null), probe(FakeFetcher().answerJson(probeUrl, probeBody(null, 0))))
        assertEquals(ProviderResult.Ok(null), probe(FakeFetcher().answerJson(probeUrl, probeBody(43, 526))))
    }

    @Test
    fun `a probe with inconsistent stats or a page size other than one fails`() {
        val invalid = ProviderResult.Failed("inconsistent pagination", unreadable = true)
        assertEquals(invalid, probe(FakeFetcher().answerJson(probeUrl, probeBody(42, 526, perPage = 100))))
        assertEquals(invalid, probe(FakeFetcher().answerJson(probeUrl, probeBody(42, 526, maxPage = 5))))
        assertEquals(invalid, probe(FakeFetcher().answerJson(probeUrl, probeBody(42, 526).replace("\"total\":526", "\"total\":526.5"))))
        assertEquals(invalid, probe(FakeFetcher().answerJson(probeUrl, probeBody(42, 526, rows = 2))))
        assertEquals(invalid, probe(FakeFetcher().answerJson(probeUrl, probeBody(null, 3, rows = 0))))
        assertEquals(ProviderResult.Failed("invalid id"), runBlocking { BuiltByBitClient(FakeFetcher(), token).probe(0L) })
    }

    @Test
    fun `a rate-limited probe carries the wait`() {
        assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(5)), probe(FakeFetcher().answer(probeUrl, FetchResult.Status(429, 5.seconds))))
    }

    @Test
    fun `a rate limit carries the clamped wait and no request follows`() {
        val fetcher = FakeFetcher().answer(url(1), FetchResult.Status(429, 5.seconds))

        assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(5)), licenses(fetcher))
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `the wait of a rate limit is a minute without a hint and never over fifteen minutes or under a second`() {
        assertEquals(Duration.ofSeconds(60), BuiltByBitClient.clampRetry(null))
        assertEquals(Duration.ofMinutes(15), BuiltByBitClient.clampRetry(3600.seconds))
        assertEquals(Duration.ofSeconds(1), BuiltByBitClient.clampRetry(0.seconds))
    }

    @Test
    fun `a retry-after over an hour from this host is read as milliseconds, other hosts keep theirs`() {
        assertEquals(5.seconds, BuiltByBitClient.retryAfterOf("api.builtbybit.com", 5000.seconds))
        assertEquals(30.seconds, BuiltByBitClient.retryAfterOf("api.builtbybit.com", 30.seconds))
        assertEquals(15.minutes, BuiltByBitClient.retryAfterOf("api.builtbybit.com", 1_000_000_000.seconds))
        assertEquals(15.minutes, BuiltByBitClient.retryAfterOf("api.builtbybit.com", 3600.seconds))
        assertEquals(1.seconds, BuiltByBitClient.retryAfterOf("api.builtbybit.com", 0.seconds))
        assertEquals(5000.seconds, BuiltByBitClient.retryAfterOf("api.spigotmc.org", 5000.seconds))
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
        val url = "https://api.builtbybit.com/v2/resources/creator/purchases?resource_ids=42,43&buyer_ids=7&external_tids=TX-1,TX-2&page=1&per_page=100"
        val fetcher = FakeFetcher().answerJson(
            url,
            """{"result":"success","data":{"purchases":[{"purchase_id":9,"content_type":"resource","content_id":42,"buyer_id":7,"external_tid":"TX-1"}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}""",
        )
        val client = BuiltByBitClient(fetcher, token)

        val result = runBlocking { client.purchases(listOf(43L, 42L, 43L), listOf(7L), listOf("TX-2", "TX-1", "TX-2")) }

        assertEquals(listOf(BuiltByBitPurchase(9, 42, 7, "TX-1")), assertIs<ProviderResult.Ok<List<BuiltByBitPurchase>>>(result).value)
        assertIs<ProviderResult.Failed>(runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("a&buyer_ids[]=8")) })
        assertIs<ProviderResult.Failed>(runBlocking { client.purchases(listOf(42L), listOf(7L), listOf("x".repeat(65))) })
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `reviews follow max_page and ask for the one resource only, and more pages than the cap fail`() {
        val reviews = "https://api.builtbybit.com/v2/resources/creator/reviews?resource_ids=42"
        fun review(id: Int) = """{"review_id":$id,"resource_id":42,"reviewer_id":7,"stars":5,"message":"ok","created_at":1700000000}"""
        fun body(max: Int, id: Int) = """{"result":"success","data":{"reviews":[${review(id)}],"stats":{"page":$id,"total":$max,"per_page":1,"max_page":$max}}}"""
        val fetcher = FakeFetcher()
            .answerJson("$reviews&page=1&per_page=100", body(2, 1))
            .answerJson("$reviews&page=2&per_page=100", body(2, 2))

        val result = runBlocking { BuiltByBitClient(fetcher, token).reviews(42L) }

        assertEquals(listOf(1L, 2L), assertIs<ProviderResult.Ok<List<BuiltByBitReview>>>(result).value.map { it.reviewId })
        val capped = FakeFetcher().answerJson("$reviews&page=1&per_page=100", body(BuiltByBitClient.MAX_PAGES + 1, 1))
        assertEquals(ProviderResult.Failed("too many pages", unreadable = true), runBlocking { BuiltByBitClient(capped, token).reviews(42L) })
    }

    @Test
    fun `only an explicit success with consistent zero counts can prove an empty page`() {
        val empty = """{"result":"success","data":{"licenses":[],"stats":{"page":1,"per_page":1,"total":0,"max_page":0}}}"""
        assertEquals(ProviderResult.Ok(emptyList<BuiltByBitLicense>()), licenses(FakeFetcher().answerJson(url(1), empty)))
        for (invalid in listOf(empty.replace("success", "unknown"), empty.replace("\"result\":\"success\",", ""), empty.replace(":0", ":1"))) {
            assertIs<ProviderResult.Failed>(licenses(FakeFetcher().answerJson(url(1), invalid)))
        }
    }

    @Test
    fun `a query that names nobody is not sent, since it would list every buyer`() {
        val fetcher = FakeFetcher()

        assertIs<ProviderResult.Failed>(runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L), emptyList()) })
        assertIs<ProviderResult.Failed>(runBlocking { BuiltByBitClient(fetcher, token).licenses(listOf(42L), listOf(-1L)) })
        assertEquals(emptyList(), fetcher.requests)
    }
}
