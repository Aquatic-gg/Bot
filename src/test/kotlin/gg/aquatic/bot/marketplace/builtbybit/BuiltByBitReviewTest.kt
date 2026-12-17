package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.reviewfeed.MarketplaceReview
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class BuiltByBitReviewTest {
    private fun read(json: String) = BuiltByBitReview.read(Json.parseToJsonElement(json))

    private fun row(stars: String = "5", message: String = "\"Great\"", id: String = "11", resource: String = "42") =
        """{"review_id":$id,"resource_id":$resource,"reviewer_id":7,"version_id":3,"stars":$stars,"message":$message,"created_at":1700000000}"""

    @Test
    fun `a row of the documented shape is read, a whole-number float counts as stars`() {
        assertEquals(BuiltByBitReview(11, 42, 7, 5, "Great", 1700000000), read(row()))
        assertEquals(4, read(row(stars = "4.0"))?.stars)
        assertEquals("", read(row(message = "null"))?.message)
    }

    @Test
    fun `a row with stars out of 1 to 5, a fraction, a missing id or a wrong type is unreadable, never a guess`() {
        val unreadable = listOf(
            row(stars = "0"), row(stars = "6"), row(stars = "4.5"), row(stars = "\"5\""), row(stars = "1e9999999"),
            row(id = "0"), row(id = "-3"), row(id = "\"11\""), row(message = "5"),
            """{"resource_id":42,"reviewer_id":7,"stars":5,"message":"x","created_at":1}""",
            """{"review_id":1,"resource_id":42,"reviewer_id":7,"stars":5,"message":"x","created_at":9999999999999}""",
            "[]",
        )

        unreadable.forEach { assertNull(read(it), it) }
    }

    @Test
    fun `a review of another resource than the one asked fails the answer instead of being dropped`() {
        val url = "https://api.builtbybit.com/v2/resources/creator/reviews?resource_ids=42&page=1&per_page=100"
        val body = """{"result":"success","data":{"reviews":[${row()},${row(id = "12", resource = "43")}],"stats":{"page":1,"per_page":100,"total":2,"max_page":1}}}"""
        val provider = BuiltByBitReviewProvider(BuiltByBitClient(FakeFetcher().answerJson(url, body), "test-token-not-real"))

        val result = runBlocking { provider.reviews(ListingRef(5L, "42")) }

        assertEquals(ProviderResult.Failed("malformed review", unreadable = true), result)
    }

    @Test
    fun `reviews of the asked resource become marketplace reviews with the marketplace ids as text`() {
        val url = "https://api.builtbybit.com/v2/resources/creator/reviews?resource_ids=42&page=1&per_page=100"
        val body = """{"result":"success","data":{"reviews":[${row()}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}"""
        val provider = BuiltByBitReviewProvider(BuiltByBitClient(FakeFetcher().answerJson(url, body), "test-token-not-real"))

        val result = runBlocking { provider.reviews(ListingRef(5L, "42")) }

        val expected = MarketplaceReview("11", "42", "7", 5, "Great", Instant.ofEpochSecond(1700000000))
        assertEquals(listOf(expected), assertIs<ProviderResult.Ok<List<MarketplaceReview>>>(result).value)
        assertIs<ProviderResult.Failed>(runBlocking { provider.reviews(ListingRef(5L, "not-a-number")) })
    }
}
