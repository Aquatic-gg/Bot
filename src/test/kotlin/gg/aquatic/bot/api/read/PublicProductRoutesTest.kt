package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PublicProductRoutesTest {
    private val clock = MutableClock()
    private var failing = false

    private val views = listOf(
        ProductView("aqua", "Aqua", ProductStatus.ACTIVE, emptyList(), "spigot", "1.21"),
        ProductView("old", "Old", ProductStatus.ARCHIVED, emptyList(), null, null),
    )

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.READ_PER_CLIENT) {
        val cache = CatalogCache(clock) {
            check(!failing) { "database down" }
            views
        }
        val routes = PublicProductRoutes(cache, ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = 3000))
        application { routing { with(routes) { install() } } }
    }

    private suspend fun HttpResponse.error() = bodyAsText()

    @Test
    fun `a slug query leaves the matched detail, its tag and the list unchanged`() = testApplication {
        serve()
        val products = ApiEndpoint.LIST_PRODUCTS.path
        val detail = client.get("$products/aqua")
        val tag = assertNotNull(detail.headers[HttpHeaders.ETag])
        val list = client.get(products)

        val selected = client.get("$products/aqua?slug=old")
        val cached = client.get("$products/aqua?slug=old") { header(HttpHeaders.IfNoneMatch, tag) }
        val missing = client.get("$products/missing?slug=aqua")
        val queriedList = client.get("$products?slug=aqua")

        assertEquals(HttpStatusCode.OK, selected.status)
        assertEquals(detail.bodyAsText(), selected.bodyAsText())
        assertEquals(tag, selected.headers[HttpHeaders.ETag])
        assertEquals(HttpStatusCode.NotModified, cached.status)
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals(list.bodyAsText(), queriedList.bodyAsText())
        assertEquals(list.headers[HttpHeaders.ETag], queriedList.headers[HttpHeaders.ETag])
    }

    @Test
    fun `an archived and an unknown slug answer with the same 404`() = testApplication {
        serve()

        val archived = client.get("/api/v1/products/old")
        val unknown = client.get("/api/v1/products/never-existed")

        assertEquals(HttpStatusCode.NotFound, archived.status)
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("""{"error":"not_found"}""", archived.error())
        assertEquals(unknown.error(), archived.error())
    }

    @Test
    fun `the 121st request in a minute is refused with 429 and Retry-After`() = testApplication {
        serve()

        repeat(120) { assertEquals(HttpStatusCode.OK, client.get(ApiEndpoint.LIST_PRODUCTS.path).status) }
        val refused = client.get(ApiEndpoint.LIST_PRODUCTS.path)

        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertEquals("60", refused.headers[HttpHeaders.RetryAfter])
        assertEquals("""{"error":"rate_limited"}""", refused.error())
    }

    @Test
    fun `a matching If-None-Match gets 304 without a body and the cache headers`() = testApplication {
        serve()
        val first = client.get("/api/v1/products/aqua")
        val etag = assertNotNull(first.headers[HttpHeaders.ETag])

        val second = client.get("/api/v1/products/aqua") { header(HttpHeaders.IfNoneMatch, "W/$etag") }

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.NotModified, second.status)
        assertEquals("", second.error())
        assertEquals(etag, second.headers[HttpHeaders.ETag])
        assertEquals("public, max-age=60, stale-if-error=86400", second.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `the tag of another resource does not give a 304`() = testApplication {
        serve()
        val list = client.get(ApiEndpoint.LIST_PRODUCTS.path)
        val oneTag = assertNotNull(client.get("/api/v1/products/aqua").headers[HttpHeaders.ETag])

        val stale = client.get(ApiEndpoint.LIST_PRODUCTS.path) { header(HttpHeaders.IfNoneMatch, oneTag) }

        assertEquals(HttpStatusCode.OK, stale.status)
        assertTrue(stale.error().startsWith("""{"products":["""))
        assertEquals(list.headers[HttpHeaders.ETag], stale.headers[HttpHeaders.ETag])
    }

    @Test
    fun `a database failure is a 500 with the error body, not a stack trace`() = testApplication {
        failing = true
        serve()

        val response = client.get(ApiEndpoint.LIST_PRODUCTS.path)

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.error())
    }
}
