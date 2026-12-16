package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseResult
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.subuser.StaffRemoveResult
import gg.aquatic.bot.subuser.SubuserService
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
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LicenseAdminRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val licenses = mockk<LicenseService>()
    private val subusers = mockk<SubuserService>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MANAGER_ROLE))

    private val product = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )
    private val expiry = Instant.ofEpochSecond(1_702_592_000)
    private val granted = License(90, 7, HOLDER, LicenseSource.MANUAL, LicenseStatus.ACTIVE, expiry, false)

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.WRITE_PER_CLIENT) {
        coEvery { catalog.admin("aqua") } returns product
        coEvery { catalog.admin("ghost") } returns null
        val routes = LicenseAdminRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.LICENSES_MANAGE), READER_ROLE to setOf(Permission.LICENSES_READ))),
            licenses,
            subusers,
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = ApiRateGuard.WRITE_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noServiceCalls() {
        coVerify(exactly = 0) { licenses.grant(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { licenses.revoke(any(), any(), any(), any()) }
        coVerify(exactly = 0) { licenses.extend(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { subusers.removeAsStaff(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an unsigned write is 401, audited as rejected without an actor, and reaches no service`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, GRANT, GRANT_BODY, signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertNull(entry.actorId)
        assertEquals("unknown_key", entry.detail)
        noServiceCalls()
    }

    @Test
    fun `the same signed write twice is refused the second time as a replay and audited`() = testApplication {
        serve()
        coEvery { licenses.grant(any(), any(), any(), any(), any()) } returns LicenseResult.Granted(granted)

        val first = call(HttpMethod.Post, GRANT, GRANT_BODY)
        val second = call(HttpMethod.Post, GRANT, GRANT_BODY)

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.Unauthorized, second.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("replay", entry.detail)
        coVerify(exactly = 1) { licenses.grant(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a caller with only licenses-read is 403 on every write, audited as denied with the actor`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()
        val reason = """{"reason":"for a test"}"""

        val statuses = listOf(
            call(HttpMethod.Post, GRANT, GRANT_BODY),
            call(HttpMethod.Post, "$USER/revoke", reason),
            call(HttpMethod.Post, "$USER/extend", """{"reason":"for a test","duration":"7d"}"""),
            call(HttpMethod.Delete, "$USER/subusers/555", reason),
        ).map { it.status }

        assertEquals(List(4) { HttpStatusCode.Forbidden }, statuses)
        assertEquals(List(4) { StaffAuditAction.API_WRITE_DENIED }, trail.events.map { it.action })
        assertEquals(setOf(STAFF), trail.events.map { it.actorId }.toSet())
        assertEquals(setOf("missing_permission"), trail.events.map { it.detail }.toSet())
        noServiceCalls()
    }

    @Test
    fun `a caller who is not on the server is 403 not_staff`() = testApplication {
        roles = MemberRoles.NotMember
        serve()

        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, GRANT, GRANT_BODY).status)
        assertEquals("not_staff", trail.events.single().detail)
        noServiceCalls()
    }

    @Test
    fun `a query cannot supply a valid holder for an invalid path`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, "/api/v1/admin/users/0/licenses/aqua", GRANT_BODY, query = "?userId=$HOLDER")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("""{"error":"invalid_field","field":"userId"}""", response.bodyAsText())
        noServiceCalls()
    }

    @Test
    fun `a path id that is not a positive number of at most 19 digits is 400 naming it and reaches no service`() = testApplication {
        serve()
        val hostile = listOf("abc", "0", "-1", "12345678901234567890", "1e5", "%20")

        val answers = hostile.map { id ->
            val response = call(HttpMethod.Post, "/api/v1/admin/users/$id/licenses/aqua", GRANT_BODY)
            response.status to response.bodyAsText()
        }

        assertEquals(List(hostile.size) { HttpStatusCode.BadRequest to """{"error":"invalid_field","field":"userId"}""" }, answers)
        val subuser = call(HttpMethod.Delete, "$USER/subusers/0", """{"reason":"for a test"}""")
        assertEquals("""{"error":"invalid_field","field":"subuserId"}""", subuser.bodyAsText())
        noServiceCalls()
    }

    @Test
    fun `a bad body is 400 naming the field and reaches no service`() = testApplication {
        serve()
        val cases = listOf(
            GRANT to """{"duration":"30d"}""" to "reason",
            GRANT to """{"reason":"ab"}""" to "reason",
            GRANT to """{"reason":"for a test","email":"a@b.c"}""" to "email",
            GRANT to """{"reason":"for a test","duration":"5m"}""" to "duration",
            GRANT to """{"reason":"for a test","duration":"3651d"}""" to "duration",
            GRANT to """{"reason":"for a test","duration":30}""" to "duration",
            "$USER/extend" to """{"reason":"for a test"}""" to "duration",
            "$USER/extend" to """{"reason":"for a test","duration":"0h"}""" to "duration",
            "$USER/revoke" to """{"reason":"for a test","duration":"7d"}""" to "duration",
        )

        for ((request, field) in cases) {
            val (path, body) = request
            val response = call(HttpMethod.Post, path, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), body)
        }
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, GRANT, "not json").status)
        noServiceCalls()
    }

    @Test
    fun `an unknown or malformed product slug is 404 or 400 and reaches no service`() = testApplication {
        serve()

        val unknown = call(HttpMethod.Post, "/api/v1/admin/users/$HOLDER/licenses/ghost/revoke", """{"reason":"for a test"}""")
        val malformed = call(HttpMethod.Post, "/api/v1/admin/users/$HOLDER/licenses/Bad%20Slug/revoke", """{"reason":"for a test"}""")

        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("""{"error":"not_found"}""", unknown.bodyAsText())
        assertEquals("""{"error":"invalid_field","field":"slug"}""", malformed.bodyAsText())
        noServiceCalls()
    }

    @Test
    fun `a grant passes the staff actor, reason, product, holder and duration to the service and answers the license`() = testApplication {
        serve()
        coEvery { licenses.grant(any(), any(), any(), any(), any()) } returns LicenseResult.Granted(granted)

        val response = call(HttpMethod.Post, GRANT, GRANT_BODY)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        val reason = checkNotNull(Reason.parse("for a test"))
        coVerify(exactly = 1) { licenses.grant(Actor.Staff(STAFF), reason, 7L, HOLDER, Duration.ofDays(30)) }
        assertEquals(
            """{"license":{"licenseId":"90","product":{"id":"7","slug":"aqua","name":"Aqua"},"source":"MANUAL","status":"ACTIVE",""" +
                """"staffSuspended":false,"expiresAt":"$expiry"}}""",
            response.bodyAsText(),
        )
        assertEquals(emptyList(), trail.events)
    }

    @Test
    fun `the signed path selects the holder, product and subuser regardless of the query`() = testApplication {
        serve()
        coEvery { subusers.removeAsStaff(any(), any(), any(), any(), any()) } returns StaffRemoveResult.Removed(hadAccess = true)

        val response = call(
            HttpMethod.Delete, "$USER/subusers/555", """{"reason":"for a test"}""",
            query = "?userId=333&slug=ghost&subuserId=666",
        )

        assertEquals(HttpStatusCode.OK, response.status)
        coVerify(exactly = 1) { subusers.removeAsStaff(Actor.Staff(STAFF), any(), HOLDER, 7L, 555L) }
    }

    @Test
    fun `revoke, extend and subuser removal answer their result shapes`() = testApplication {
        serve()
        coEvery { licenses.revoke(any(), any(), any(), any()) } returns LicenseResult.Revoked(1, 2)
        coEvery { licenses.extend(any(), any(), any(), any(), any()) } returns LicenseResult.Extended(90, expiry)
        coEvery { subusers.removeAsStaff(any(), any(), any(), any(), any()) } returns StaffRemoveResult.Removed(hadAccess = true)

        val revoked = call(HttpMethod.Post, "$USER/revoke", """{"reason":"for a test"}""").bodyAsText()
        val extended = call(HttpMethod.Post, "$USER/extend", """{"reason":"for a test","duration":"7d"}""").bodyAsText()
        val removed = call(HttpMethod.Delete, "$USER/subusers/555", """{"reason":"for a test"}""").bodyAsText()

        assertEquals("""{"licensesRevoked":1,"subusersEnded":2}""", revoked)
        assertEquals("""{"licenseId":"90","expiresAt":"$expiry"}""", extended)
        assertEquals("""{"hadAccess":true}""", removed)
        val reason = checkNotNull(Reason.parse("for a test"))
        coVerify(exactly = 1) { licenses.extend(Actor.Staff(STAFF), reason, 7L, HOLDER, Duration.ofDays(7)) }
        coVerify(exactly = 1) { subusers.removeAsStaff(Actor.Staff(STAFF), reason, HOLDER, 7L, 555L) }
    }

    @Test
    fun `every refusal of a service has its own status and code`() = testApplication {
        serve()
        val results = mapOf(
            LicenseResult.SelfAction to (HttpStatusCode.Forbidden to "self_action"),
            LicenseResult.AlreadyGranting to (HttpStatusCode.Conflict to "already_granting"),
            LicenseResult.NothingToRevoke to (HttpStatusCode.Conflict to "nothing_to_revoke"),
            LicenseResult.NoLicense to (HttpStatusCode.NotFound to "no_license"),
            LicenseResult.NoExpiry to (HttpStatusCode.Conflict to "no_expiry"),
            LicenseResult.UnknownProduct to (HttpStatusCode.NotFound to "not_found"),
        )

        for ((result, expected) in results) {
            coEvery { licenses.revoke(any(), any(), any(), any()) } returns result
            val response = call(HttpMethod.Post, "$USER/revoke", """{"reason":"for a test of ${expected.second}"}""")
            assertEquals(expected.first, response.status, result.toString())
            assertEquals("""{"error":"${expected.second}"}""", response.bodyAsText(), result.toString())
        }
        coEvery { subusers.removeAsStaff(any(), any(), any(), any(), any()) } returns StaffRemoveResult.NotSubuser
        assertEquals("""{"error":"not_subuser"}""", call(HttpMethod.Delete, "$USER/subusers/555", """{"reason":"for a test"}""").bodyAsText())
        coEvery { subusers.removeAsStaff(any(), any(), any(), any(), any()) } returns StaffRemoveResult.OwnLicense
        assertEquals("""{"error":"self_action"}""", call(HttpMethod.Delete, "$USER/subusers/556", """{"reason":"for a test"}""").bodyAsText())
    }

    @Test
    fun `a failing service is 500 and does not leak the failure`() = testApplication {
        serve()
        coEvery { licenses.revoke(any(), any(), any(), any()) } throws IllegalStateException("database password is hunter2")

        val response = call(HttpMethod.Post, "$USER/revoke", """{"reason":"for a test"}""")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }

    @Test
    fun `past the per-client budget a write is 429 with Retry-After`() = testApplication {
        serve(perClient = 1)
        coEvery { licenses.revoke(any(), any(), any(), any()) } returns LicenseResult.Revoked(1, 0)

        val first = call(HttpMethod.Post, "$USER/revoke", """{"reason":"for a test"}""")
        val second = call(HttpMethod.Post, "$USER/revoke", """{"reason":"for another test"}""")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertEquals("60", second.headers["Retry-After"])
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
        coVerify(exactly = 1) { licenses.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a body over 16 KiB is 413 and audited as payload_too_large`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, "$USER/revoke", """{"reason":"${"x".repeat(17 * 1024)}"}""")

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("payload_too_large", entry.detail)
        noServiceCalls()
    }

    private companion object {
        const val MANAGER_ROLE = 10L
        const val READER_ROLE = 11L
        const val HOLDER = 222222222222222222L
        const val USER = "/api/v1/admin/users/$HOLDER/licenses/aqua"
        const val GRANT = USER
        const val GRANT_BODY = """{"reason":"for a test","duration":"30d"}"""
    }
}
