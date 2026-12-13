package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditFilter
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditSlice
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class AuditRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val query = mockk<AuditQuery>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(AUDITOR_ROLE))

    private val product = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.READ_PER_CLIENT) {
        coEvery { catalog.admin("aqua") } returns product
        coEvery { catalog.admin("ghost") } returns null
        val routes = AuditRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(AUDITOR_ROLE to setOf(Permission.AUDIT_READ), OTHER_ROLE to setOf(Permission.LICENSES_READ))),
            query,
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noSearch() = coVerify(exactly = 0) { query.search(any(), any(), any(), any(), any(), any()) }

    private fun entry(id: Long, target: AuditTarget, actor: Actor? = Actor.Staff(STAFF)) = AuditEntry(
        id, OffsetDateTime.parse("2023-11-14T22:13:20Z"), actor, AuditAction("punishment.create"), target, 987654L, "for a test",
        Snapshot(mapOf("expires_at" to null)), Snapshot(mapOf("expires_at" to "2030-01-01T00:00:00Z")),
    )

    @Test
    fun `an unsigned search is 401 and audited as a read rejection without an actor`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"1"}""", signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertNull(entry.actorId)
        noSearch()
    }

    @Test
    fun `without audit-read a search is 403 and audited as a read denial with the actor`() = testApplication {
        roles = MemberRoles.Member(setOf(OTHER_ROLE))
        serve()

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"1"}""")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        assertEquals("missing_permission", entry.detail)
        noSearch()
    }

    @Test
    fun `a page over fifty is 400 naming limit and audited as limit_exceeded, a limit under one is 400 too`() = testApplication {
        serve()

        val over = call(HttpMethod.Post, SEARCH, """{"userId":"1","limit":51}""")
        val zero = call(HttpMethod.Post, SEARCH, """{"userId":"1","limit":0}""")
        val text = call(HttpMethod.Post, SEARCH, """{"userId":"1","limit":"5"}""")

        for (response in listOf(over, zero, text)) {
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("""{"error":"invalid_field","field":"limit"}""", response.bodyAsText())
        }
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        assertEquals("limit_exceeded", entry.detail)
        noSearch()
    }

    @Test
    fun `a body without a filter, with a member and a product, with a reason or a bad id is 400 and reads nothing`() = testApplication {
        serve()
        val cases = listOf(
            """{}""" to """{"error":"invalid_field"}""",
            """{"limit":5}""" to """{"error":"invalid_field"}""",
            """{"userId":"1","product":"aqua"}""" to """{"error":"invalid_field","field":"product"}""",
            """{"userId":"1","reason":"for a test"}""" to """{"error":"invalid_field","field":"reason"}""",
            """{"userId":"1","email":"a@b.c"}""" to """{"error":"invalid_field","field":"email"}""",
            """{"userId":"0"}""" to """{"error":"invalid_field","field":"userId"}""",
            """{"userId":1}""" to """{"error":"invalid_field","field":"userId"}""",
            """{"actorId":"-3"}""" to """{"error":"invalid_field","field":"actorId"}""",
            """{"userId":"1","before":"abc"}""" to """{"error":"invalid_field","field":"before"}""",
            """{"product":"Bad Slug"}""" to """{"error":"invalid_field","field":"product"}""",
        )

        for ((body, expected) in cases) {
            val response = call(HttpMethod.Post, SEARCH, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals(expected, response.bodyAsText(), body)
        }
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, SEARCH, "not json").status)
        noSearch()
    }

    @Test
    fun `an unknown product is 404`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, SEARCH, """{"product":"ghost"}""")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("""{"error":"not_found"}""", response.bodyAsText())
        noSearch()
    }

    @Test
    fun `a query string has no effect, the filter and the paging come from the signed body only`() = testApplication {
        serve()
        coEvery { query.search(any(), any(), any(), any(), any(), any()) } returns AuditSlice.EMPTY

        val response = call(HttpMethod.Post, SEARCH, """{"product":"aqua"}""", query = "?userId=999&limit=50&before=3&actorId=5")

        assertEquals(HttpStatusCode.OK, response.status)
        coVerify(exactly = 1) {
            query.search(Actor.Staff(STAFF), setOf(AUDITOR_ROLE), AuditFilter(productId = 7L), 25, null, "/api/v1/admin/audit/search")
        }
    }

    @Test
    fun `a search passes the filter, limit and position of the body and answers only what the audit command shows`() = testApplication {
        serve()
        val slice = AuditSlice(
            entries = listOf(
                entry(30, AuditTarget(AuditTargetKind.USER, 987654L)),
                entry(29, AuditTarget(AuditTargetKind.PRODUCT, 7L), actor = Actor.System("expiry")),
                entry(28, AuditTarget(AuditTargetKind.LICENSE, 90L), actor = null),
                entry(27, AuditTarget(AuditTargetKind.ACCESS, 0L)),
            ),
            targetUsers = mapOf(987654L to 222L),
            productSlugs = mapOf(7L to "aqua"),
            nextBefore = 27,
        )
        coEvery { query.search(any(), any(), any(), any(), any(), any()) } returns slice

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"222","actorId":"333","limit":4,"before":"31"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        coVerify(exactly = 1) {
            query.search(Actor.Staff(STAFF), setOf(AUDITOR_ROLE), AuditFilter(userId = 222L, actorId = 333L), 4, 31L, "/api/v1/admin/audit/search")
        }
        val at = "2023-11-14T22:13:20Z"
        val common = "\"occurredAt\":\"$at\""
        val tail = """"action":"punishment.create","reason":"for a test","changedKeys":["expires_at"],"target":"""
        assertEquals(
            """{"entries":[""" +
                """{"id":"30",$common,"actor":{"kind":"staff","userId":"$STAFF"},$tail{"kind":"USER","userId":"222"}},""" +
                """{"id":"29",$common,"actor":{"kind":"system","source":"expiry"},$tail{"kind":"PRODUCT","productId":"7","slug":"aqua"}},""" +
                """{"id":"28",$common,"actor":null,$tail{"kind":"LICENSE","licenseId":"90"}},""" +
                """{"id":"27",$common,"actor":{"kind":"staff","userId":"$STAFF"},$tail{"kind":"ACCESS"}}],"nextBefore":"27"}""",
            response.bodyAsText(),
        )
        val text = response.bodyAsText()
        assertFalse("2030" in text)
        assertFalse("987654" in text)
    }

    @Test
    fun `an erased member target has no user id on the wire`() = testApplication {
        serve()
        val slice = AuditSlice(listOf(entry(5, AuditTarget(AuditTargetKind.USER, 11L))), mapOf(11L to null), emptyMap(), null)
        coEvery { query.search(any(), any(), any(), any(), any(), any()) } returns slice

        val body = call(HttpMethod.Post, SEARCH, """{"actorId":"333"}""").bodyAsText()

        assertEquals(true, body.contains(""""target":{"kind":"USER","userId":null}"""), body)
        assertEquals(true, body.endsWith(""""nextBefore":null}"""), body)
    }

    @Test
    fun `a body over 16 KiB is 413 and audited, past the per-client budget a call is 429 and audited`() = testApplication {
        serve(perClient = 2)
        coEvery { query.search(any(), any(), any(), any(), any(), any()) } returns AuditSlice.EMPTY

        val large = call(HttpMethod.Post, SEARCH, """{"userId":"${"1".repeat(17 * 1024)}"}""")
        val ok = call(HttpMethod.Post, SEARCH, """{"userId":"1"}""")
        val limited = call(HttpMethod.Post, SEARCH, """{"userId":"2"}""")

        assertEquals(HttpStatusCode.PayloadTooLarge, large.status)
        assertEquals(HttpStatusCode.OK, ok.status)
        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
        assertEquals(listOf(StaffAuditAction.API_READ_REJECTED, StaffAuditAction.API_READ_REJECTED), trail.actions())
        assertEquals(listOf("payload_too_large", "rate_limited"), trail.events.map { it.detail })
    }

    @Test
    fun `a failing search is 500 and does not leak the failure`() = testApplication {
        serve()
        coEvery { query.search(any(), any(), any(), any(), any(), any()) } throws IllegalStateException("database password is hunter2")

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"1"}""")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }

    private companion object {
        const val AUDITOR_ROLE = 10L
        const val OTHER_ROLE = 11L
        const val SEARCH = "/api/v1/admin/audit/search"
    }
}
