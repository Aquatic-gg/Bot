package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class BuiltByBitUpdateClientTest {
    private val token = "test-token-not-real"
    private val base = "https://api.builtbybit.com/v2/resources/creator"

    private fun url(endpoint: String, page: Int) = "$base/$endpoint?resource_ids=42&page=$page&per_page=100"

    private fun fixture(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/release/$name")) { "missing fixture $name" }.use { it.readBytes().decodeToString() }

    private fun updates(fetcher: FakeFetcher) = runBlocking { BuiltByBitUpdateClient(fetcher, token).updates(42L) }

    @Test
    fun `updates and versions of a resource are read`() {
        val fetcher = FakeFetcher()
            .answerJson(url("updates", 1), fixture("builtbybit-updates-match.json"))
            .answerJson(url("versions", 1), fixture("builtbybit-versions.json"))
        val client = BuiltByBitUpdateClient(fetcher, token)

        val updates = assertIs<ProviderResult.Ok<List<BuiltByBitUpdate>>>(runBlocking { client.updates(42L) })
        val versions = assertIs<ProviderResult.Ok<List<BuiltByBitVersion>>>(runBlocking { client.versions(42L) })

        assertEquals(listOf(21L, 20L), updates.value.map { it.updateId })
        assertEquals(listOf("1.2.0", "1.1.0"), versions.value.map { it.name })
    }

    @Test
    fun `a row of another resource fails the answer`() {
        val body = fixture("builtbybit-updates-match.json").replace("\"resource_id\":42", "\"resource_id\":43")
        assertEquals(ProviderResult.Failed("row of another resource", unreadable = true), updates(FakeFetcher().answerJson(url("updates", 1), body)))
    }

    @Test
    fun `a malformed row fails the answer instead of being skipped`() {
        val result = updates(FakeFetcher().answerJson(url("updates", 1), fixture("builtbybit-updates-malformed.json")))
        assertEquals(ProviderResult.Failed("malformed updates row", unreadable = true), result)
    }

    @Test
    fun `a 429 gives rate limited`() {
        val fetcher = FakeFetcher().answer(url("updates", 1), FetchResult.Status(429, 30.seconds))
        assertEquals(ProviderResult.RateLimited(java.time.Duration.ofSeconds(30)), updates(fetcher))
    }

    @Test
    fun `an error body with a rate limit code gives rate limited`() {
        val body = """{"result":"error","error":{"code":"RateLimitExceededError"}}"""
        assertIs<ProviderResult.RateLimited>(updates(FakeFetcher().answerJson(url("updates", 1), body)))
    }

    @Test
    fun `with three pages the first and the last are read, not the one after the first`() {
        fun row(id: Int, date: Int) = """{"update_id":$id,"resource_id":42,"title":"t$id","message":"m","update_date":$date}"""
        fun page(page: Int, rows: String) = """{"result":"success","data":{"updates":[$rows],
            "stats":{"total":201,"page":$page,"per_page":100,"max_page":3}}}"""
        val first = (1..100).joinToString(",") { row(it, 1700000000 + it) }
        val fetcher = FakeFetcher()
            .answerJson(url("updates", 1), page(1, first))
            .answerJson(url("updates", 3), page(3, row(201, 1700000201)))

        val result = assertIs<ProviderResult.Ok<List<BuiltByBitUpdate>>>(updates(fetcher))

        assertEquals(101, result.value.size)
        assertEquals(201L, result.value.last().updateId)
        assertEquals(listOf(url("updates", 1), url("updates", 3)), fetcher.requests.map { it.url })
    }

    @Test
    fun `a last page that disagrees with the first fails the answer`() {
        fun row(id: Int) = """{"update_id":$id,"resource_id":42,"title":"t","message":"m","update_date":1700000000}"""
        val first = (1..100).joinToString(",") { row(it) }
        val fetcher = FakeFetcher()
            .answerJson(url("updates", 1), """{"result":"success","data":{"updates":[$first],"stats":{"total":101,"page":1,"per_page":100,"max_page":2}}}""")
            .answerJson(url("updates", 2), """{"result":"success","data":{"updates":[${row(101)}],"stats":{"total":101,"page":2,"per_page":50,"max_page":2}}}""")
        assertIs<ProviderResult.Failed>(updates(fetcher))
    }

    @Test
    fun `an unauthorized answer fails`() {
        assertEquals(ProviderResult.Failed("unauthorized"), updates(FakeFetcher().answer(url("updates", 1), FetchResult.Status(403, null))))
    }
}
