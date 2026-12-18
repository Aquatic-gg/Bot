package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewProduct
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
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PublicReviewRoutesTest {
    private val clock = MutableClock()
    private val store = mockk<ReviewStore>()
    private val catalog = mockk<ProductCatalog>()

    private val aqua = ReviewProduct(7, "aqua", "Aqua")
    private val posted = Instant.parse("2026-03-01T10:00:00Z")
    private val review = Review(
        id = 41,
        origin = ReviewOrigin.MARKETPLACE,
        marketplace = Marketplace.BUILTBYBIT,
        reviewRef = "ref-secret",
        product = aqua,
        rating = 5,
        text = "Great plugin",
        author = "Kara",
        reviewedAt = posted,
        sortAt = posted,
        sourceUrl = null,
        verifiedBuyer = true,
        state = ReviewState.VISIBLE,
        moderation = null,
        delisted = false,
        firstSeenAt = posted,
    )
    private val aggregate = ReviewAggregate(2, 2, mapOf(5 to 1, 4 to 1))
    private val next = ReviewCursor(posted, 41)

    private fun product(status: ProductStatus) = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, status,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.READ_PER_CLIENT) {
        coEvery { store.publicPage(any(), any(), any()) } returns ReviewPage(listOf(review), next)
        coEvery { store.aggregate(any()) } returns aggregate
        coEvery { store.aggregatesByProduct() } returns mapOf(aqua to aggregate)
        coEvery { catalog.admin("aqua") } returns product(ProductStatus.ACTIVE)
        coEvery { catalog.admin("old") } returns product(ProductStatus.ARCHIVED)
        coEvery { catalog.admin("ghost") } returns null
        val routes = PublicReviewRoutes(store, catalog, ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = 3000))
        application { routing { with(routes) { install() } } }
    }

    private fun JsonObject.reviews() = getValue("reviews").jsonArray.map { it.jsonObject }

    @Test
    fun `a review carries exactly the documented keys and no marketplace reference`() = testApplication {
        serve()

        val overall = client.get("/api/v1/reviews")
        val product = client.get("/api/v1/products/aqua/reviews")

        val all = Json.parseToJsonElement(overall.bodyAsText()).jsonObject
        assertEquals(
            setOf("id", "product", "rating", "text", "author", "date", "origin", "marketplace", "verifiedBuyer", "sourceUrl"),
            all.reviews().single().keys,
        )
        assertEquals(setOf("reviews", "nextCursor", "aggregate", "products"), all.keys)
        assertEquals(setOf("count", "rated", "average", "stars"), all.getValue("aggregate").jsonObject.keys)
        assertEquals(setOf("1", "2", "3", "4", "5"), all.getValue("aggregate").jsonObject.getValue("stars").jsonObject.keys)
        assertEquals(setOf("slug", "name", "aggregate"), all.getValue("products").jsonArray.single().jsonObject.keys)
        val one = Json.parseToJsonElement(product.bodyAsText()).jsonObject
        assertEquals(setOf("product", "reviews", "nextCursor", "aggregate"), one.keys)
        assertEquals(false, overall.bodyAsText().contains("ref-secret"))
    }

    @Test
    fun `the average is a two decimal number and an unrated scope has none`() = testApplication {
        serve()
        coEvery { store.aggregate(null) } returns ReviewAggregate(1, 0, emptyMap())

        val empty = Json.parseToJsonElement(client.get("/api/v1/reviews").bodyAsText()).jsonObject.getValue("aggregate").jsonObject
        val rated = Json.parseToJsonElement(client.get("/api/v1/products/aqua/reviews").bodyAsText()).jsonObject.getValue("aggregate").jsonObject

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

        coVerify { store.publicPage(null, 20, null) }
        coVerify { store.publicPage(null, 50, next) }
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
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/products/aqua/reviews?limit=0").status)
        coVerify(exactly = 0) { store.publicPage(any(), any(), any()) }
    }

    @Test
    fun `an archived, unknown or malformed slug answers one 404`() = testApplication {
        serve()

        val answers = listOf("old", "ghost", "NOT A SLUG").map { client.get("/api/v1/products/$it/reviews") }

        assertEquals(List(3) { HttpStatusCode.NotFound }, answers.map { it.status })
        assertEquals(setOf("""{"error":"not_found"}"""), answers.map { it.bodyAsText() }.toSet())
        coVerify(exactly = 0) { store.publicPage(any(), any(), any()) }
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
        coEvery { store.publicPage(any(), any(), any()) } throws IllegalStateException("database down")

        val response = client.get("/api/v1/reviews")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }
}
