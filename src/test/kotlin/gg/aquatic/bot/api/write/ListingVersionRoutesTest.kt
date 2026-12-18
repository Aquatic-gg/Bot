package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.marketplace.version.MarketplaceVersionService
import gg.aquatic.bot.marketplace.version.MemoryVersionRecords
import gg.aquatic.bot.marketplace.version.VersionRead
import gg.aquatic.bot.marketplace.version.VersionReader
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListingVersionRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val secret = "0123456789abcdef0123456789abcdef".toByteArray()
    private val trail = RecordingAuditTrail()
    private val records = MemoryVersionRecords()
    private val reads = AtomicInteger()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MANAGER_ROLE))
    private val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")

    private val product = Product(
        1, "aqua", "Aqua", null, null, null, null, ProductStatus.ACTIVE, stamp, stamp,
        listOf(Listing(Marketplace.POLYMART, "https://polymart.org/resource/aqua.7", 1000, ListingCurrency.USD)),
    )

    private fun versions(readers: Map<Marketplace, VersionReader> = mapOf(Marketplace.POLYMART to VersionReader { reads.incrementAndGet(); VersionRead.Found("2.0", null) })) =
        MarketplaceVersionService(readers, records, { listOf(product) }, {}, clock)

    private fun ApplicationTestBuilder.serve(service: MarketplaceVersionService? = versions(), audit: StaffAuditTrail = trail) {
        val routes = ListingVersionRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to secret)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.PRODUCTS_MANAGE), VIEWER_ROLE to setOf(Permission.DASHBOARD_VIEW))),
            service,
            audit,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.WRITE_PER_CLIENT, total = ApiRateGuard.WRITE_TOTAL),
            clock,
        )
        application { routing { with(routes) { install() } } }
    }

    private suspend fun ApplicationTestBuilder.refresh(
        slug: String = "aqua",
        marketplace: String = "polymart",
        signed: Boolean = true,
        body: String = "{}",
    ): HttpResponse {
        val path = "/api/v1/admin/products/$slug/listings/$marketplace/refresh"
        val timestamp = clock.instant().epochSecond.toString()
        return client.post(path) {
            setBody(body)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            if (signed) {
                header(RequestSignature.KEY_HEADER, "site")
                header(RequestSignature.TIMESTAMP_HEADER, timestamp)
                header(RequestSignature.ACTOR_HEADER, STAFF.toString())
                header(
                    RequestSignature.SIGNATURE_HEADER,
                    RequestSignature.sign(secret, timestamp, "POST", path, STAFF.toString(), body.toByteArray()),
                )
            }
        }
    }

    @Test
    fun `an unsigned call is 401 and asks no marketplace`() = testApplication {
        serve()

        val response = refresh(signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(0, reads.get())
    }

    @Test
    fun `a signed call from someone without products-manage is 403 and asks no marketplace`() = testApplication {
        roles = MemberRoles.Member(setOf(VIEWER_ROLE))
        serve()

        val response = refresh()

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(0, reads.get())
        assertTrue(trail.of(StaffAuditAction.LISTING_VERSION_REFRESH).isEmpty())
    }

    @Test
    fun `an unknown product is 404 not_found and a product without the listing is 404 listing_missing`() = testApplication {
        serve()

        val unknown = refresh(slug = "other")
        val noListing = refresh(marketplace = "builtbybit")

        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("""{"error":"not_found"}""", unknown.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, noListing.status)
        assertEquals("""{"error":"listing_missing"}""", noListing.bodyAsText())
        assertEquals(0, reads.get())
    }

    @Test
    fun `an unknown marketplace and a body with a field are 400`() = testApplication {
        serve()

        val marketplace = refresh(marketplace = "nowhere")
        val extra = refresh(body = """{"url":"https://example.com"}""")

        assertEquals("""{"error":"invalid_field","field":"marketplace"}""", marketplace.bodyAsText())
        assertEquals("""{"error":"invalid_field","field":"url"}""", extra.bodyAsText())
    }

    @Test
    fun `a second refresh within 60 seconds is 429 with Retry-After and sends no marketplace request`() = testApplication {
        serve()

        val first = refresh()
        clock.advance(Duration.ofSeconds(20))
        val second = refresh()

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertEquals("40", second.headers[HttpHeaders.RetryAfter])
        assertEquals("""{"error":"rate_limited"}""", second.bodyAsText())
        assertEquals(1, reads.get())

        clock.advance(Duration.ofSeconds(41))
        assertEquals(HttpStatusCode.OK, refresh().status)
    }

    @Test
    fun `two simultaneous refreshes of one listing read once and the other is 429 with Retry-After`() = testApplication {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        serve(
            versions(mapOf(Marketplace.POLYMART to VersionReader { reads.incrementAndGet(); entered.complete(Unit); gate.await(); VersionRead.Found("2.0", null) })),
        )

        coroutineScope {
            val first = async { refresh() }
            entered.await()
            clock.advance(Duration.ofSeconds(1))
            val second = refresh()
            gate.complete(Unit)

            assertEquals(HttpStatusCode.TooManyRequests, second.status)
            assertEquals("59", second.headers[HttpHeaders.RetryAfter])
            assertEquals(HttpStatusCode.OK, first.await().status)
        }
        assertEquals(1, reads.get())
    }

    @Test
    fun `a refresh that fails before it completes does not start the cooldown`() = testApplication {
        var broken = true
        serve(MarketplaceVersionService(mapOf(Marketplace.POLYMART to VersionReader { VersionRead.Found("2.0", null) }), records, { if (broken) error("db down") else listOf(product) }, {}, clock))

        val failed = refresh()
        broken = false
        clock.advance(Duration.ofSeconds(1))
        val retried = refresh()

        assertEquals(HttpStatusCode.InternalServerError, failed.status)
        assertEquals(HttpStatusCode.OK, retried.status)
    }

    @Test
    fun `a refresh whose write the store rejects is 500, is recorded as failed and does not start the cooldown`() = testApplication {
        records.unwritable += 1L
        serve()

        val failed = refresh()
        records.unwritable.clear()
        clock.advance(Duration.ofSeconds(1))
        val retried = refresh()

        assertEquals(HttpStatusCode.InternalServerError, failed.status)
        assertEquals(HttpStatusCode.OK, retried.status)
        assertEquals(listOf("aqua:polymart:failed", "aqua:polymart:updated"), trail.of(StaffAuditAction.LISTING_VERSION_REFRESH).map { it.detail })
    }

    @Test
    fun `without a configured marketplace the answer is 503`() = testApplication {
        serve(service = null)

        val none = refresh()

        assertEquals(HttpStatusCode.ServiceUnavailable, none.status)
        assertEquals("""{"error":"unavailable"}""", none.bodyAsText())
    }

    @Test
    fun `a marketplace without a reader is 503 and does not start the cooldown`() = testApplication {
        serve(service = versions(emptyMap()))

        val first = refresh()
        clock.advance(Duration.ofSeconds(1))
        val second = refresh()

        assertEquals(HttpStatusCode.ServiceUnavailable, first.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, second.status)
    }

    @Test
    fun `a refresh answers with the outcome and the stored state, and is recorded as a staff access`() = testApplication {
        serve()

        val response = refresh()

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        val answer = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("updated", answer.getValue("outcome").jsonPrimitive.content)
        assertEquals(answer.keys, propertyNames("ListingVersionRefresh"))
        assertEquals(answer.getValue("marketplaceVersion").jsonObject.keys, propertyNames("MarketplaceVersionState"))
        val event = trail.of(StaffAuditAction.LISTING_VERSION_REFRESH).single()
        assertEquals(STAFF, event.actorId)
        assertEquals("aqua:polymart:updated", event.detail)
        assertNull(event.subjectId)
    }

    @Test
    fun `a trail that fails does not change the answer`() = testApplication {
        serve(audit = object : StaffAuditTrail {
            override suspend fun record(event: StaffAuditEvent) = error("trail down")
        })

        assertEquals(HttpStatusCode.OK, refresh().status)
    }

    private fun propertyNames(schema: String): Set<String> {
        val spec = checkNotNull(ListingVersionRoutesTest::class.java.getResourceAsStream("/api/openapi.json")).use {
            Json.parseToJsonElement(it.readBytes().decodeToString()).jsonObject
        }
        val schemas = spec.getValue("components").jsonObject.getValue("schemas").jsonObject
        return schemas.getValue(schema).jsonObject.getValue("properties").jsonObject.keys
    }

    private companion object {
        const val STAFF = 4242L
        const val MANAGER_ROLE = 10L
        const val VIEWER_ROLE = 11L
    }
}
