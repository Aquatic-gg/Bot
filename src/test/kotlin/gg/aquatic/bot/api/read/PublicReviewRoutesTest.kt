package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.reviews.store.ReviewStore
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PublicReviewRoutesTest {
    private val clock = MutableClock()
    private val store = mockk<ReviewStore>()

    private val posted = Instant.parse("2026-03-01T10:00:00Z")
    private val review = Review(
        id = 41,
        rating = 5,
        text = "Great plugin",
        author = "Kara",
        reviewedAt = posted,
        sortAt = posted,
        state = ReviewState.VISIBLE,
        moderation = null,
        firstSeenAt = posted,
    )
    private val aggregate = ReviewAggregate(2, 2, mapOf(5 to 1, 4 to 1))
    private val next = ReviewCursor(posted, 41)

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.READ_PER_CLIENT) {
        coEvery { store.publicPage(any(), any()) } returns ReviewPage(listOf(review), next)
        coEvery { store.aggregate() } returns aggregate
        val routes = PublicReviewRoutes(store, ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = 3000))
        application { routing { with(routes) { install() } } }
    }

    private fun JsonObject.reviews() = getValue("reviews").jsonArray.map { it.jsonObject }

    @Test
    fun `the list answers reviews, nextCursor and aggregate only`() = testApplication {
        serve()

        val all = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject

        assertEquals(setOf("reviews", "nextCursor", "aggregate"), all.keys)
        assertEquals(setOf("count", "rated", "average", "stars"), all.getValue("aggregate").jsonObject.keys)
        assertEquals(setOf("1", "2", "3", "4", "5"), all.getValue("aggregate").jsonObject.getValue("stars").jsonObject.keys)
    }

    @Test
    fun `a review item has id, rating, text, author and date only`() = testApplication {
        serve()

        val all = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject

        assertEquals(setOf("id", "rating", "text", "author", "date"), all.reviews().single().keys)
    }

    @Test
    fun `the average is a two decimal number and an unrated scope has none`() = testApplication {
        serve()

        val rated = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject.getValue("aggregate").jsonObject
        coEvery { store.aggregate() } returns ReviewAggregate(1, 0, emptyMap())
        val empty = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject.getValue("aggregate").jsonObject

        assertEquals("null", empty.getValue("average").toString())
        assertEquals("4.50", rated.getValue("average").toString())
    }

    @Test
    fun `a page has a strong tag, answers 304 on a match and may be cached for a minute`() = testApplication {
        serve()

        val first = client.get("/api/v1/reviews")
        val tag = assertNotNull(first.headers[HttpHeaders.ETag])
        val again = client.get("/api/v1/reviews") { header(HttpHeaders.IfNoneMatch, tag) }
        val other = client.get("/api/v1/reviews") { header(HttpHeaders.IfNoneMatch, "\"stale\"") }

        assertEquals("public, max-age=60", first.headers[HttpHeaders.CacheControl])
        assertEquals(false, tag.startsWith("W/"))
        assertEquals(HttpStatusCode.NotModified, again.status)
        assertEquals("public, max-age=60", again.headers[HttpHeaders.CacheControl])
        assertEquals(HttpStatusCode.OK, other.status)
    }

    @Test
    fun `the limit defaults to 20, takes 1 to 50 and the cursor reaches the store as sent`() = testApplication {
        serve()

        client.get("/api/v1/reviews")
        client.get("/api/v1/reviews?limit=50&cursor=${next.encode()}")

        coVerify { store.publicPage(20, null) }
        coVerify { store.publicPage(50, next) }
        val page = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject
        assertEquals(next.encode(), page.getValue("nextCursor").jsonPrimitive.content)
    }

    @Test
    fun `a bad limit or cursor is 400 invalid_field naming it and never reaches the store`() = testApplication {
        serve()
        val cases = listOf(
            "limit=0" to "limit",
            "limit=51" to "limit",
            "limit=-1" to "limit",
            "limit=abc" to "limit",
            "limit=" to "limit",
            "limit=99999999999" to "limit",
            "cursor=garbage!" to "cursor",
            "cursor=" to "cursor",
            "cursor=${"A".repeat(200)}" to "cursor",
        )

        for ((query, field) in cases) {
            val response = client.get("/api/v1/reviews?$query")
            assertEquals(HttpStatusCode.BadRequest, response.status, query)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), query)
            assertNull(response.headers[HttpHeaders.ETag], query)
        }
        coVerify(exactly = 0) { store.publicPage(any(), any()) }
    }

    @Test
    fun `the product review route is gone and answers 404`() = testApplication {
        serve()

        val response = client.get("/api/v1/products/crates/reviews")

        assertEquals(HttpStatusCode.NotFound, response.status)
        coVerify(exactly = 0) { store.publicPage(any(), any()) }
    }

    @Test
    fun `past the per-client budget a read is 429`() = testApplication {
        serve(perClient = 1)

        val first = client.get("/api/v1/reviews")
        val second = client.get("/api/v1/reviews")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertNotNull(second.headers[HttpHeaders.RetryAfter])
    }

    @Test
    fun `a store failure is 500 without detail`() = testApplication {
        serve()
        coEvery { store.publicPage(any(), any()) } throws IllegalStateException("database down")

        val response = client.get("/api/v1/reviews")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }
}
