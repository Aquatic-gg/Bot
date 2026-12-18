package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BuiltByBitMemberTest {
    private val url = "https://api.builtbybit.com/v1/members/7"

    private fun name(json: String): ProviderResult<String?> =
        runBlocking { BuiltByBitClient(FakeFetcher().apply { answerJson(url, json) }, "test-token-not-real").memberName(7) }

    private fun member(username: String) = """{"result":"success","data":{"member_id":7,"username":$username}}"""

    @Test
    fun `the username of the member is the author name`() {
        assertEquals(ProviderResult.Ok("Steve"), name(member("\"Steve\"")))
        assertEquals(ProviderResult.Ok("Steve"), name(member("\"  Steve \"")))
    }

    @Test
    fun `a missing, empty, overlong or control-laden username is no name, never a stored guess`() {
        val none = listOf(
            member("null"), member("\"\""), member("\"   \""), member("5"), member("\"${"x".repeat(65)}\""),
            member("\"Ste\\u0007ve\""), member("\"Ste\\nve\""), """{"result":"success","data":{}}""",
        )

        none.forEach { assertEquals(ProviderResult.Ok(null), name(it), it) }
        assertEquals(ProviderResult.Ok("x".repeat(64)), name(member("\"${"x".repeat(64)}\"")))
    }

    @Test
    fun `an unreadable answer or a failed request is a failure to retry, a rate limit says wait`() {
        assertIs<ProviderResult.Failed>(name("[]"))
        assertIs<ProviderResult.Failed>(name("""{"result":"error","error":{"code":"not_found"}}"""))
        assertIs<ProviderResult.RateLimited>(name("""{"result":"error","error":{"code":"rate_limited"}}"""))

        val fetcher = FakeFetcher().apply { answer(url, FetchResult.Timeout) }
        assertEquals(ProviderResult.Failed("timeout"), runBlocking { BuiltByBitClient(fetcher, "test-token-not-real").memberName(7) })
        assertIs<ProviderResult.Failed>(runBlocking { BuiltByBitClient(fetcher, "test-token-not-real").memberName(0) })
    }
}
