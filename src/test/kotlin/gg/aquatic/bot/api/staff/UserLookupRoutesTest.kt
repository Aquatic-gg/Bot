package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.lookup.LicenseDetail
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.lookup.UserProfile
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
import kotlin.test.Test
import kotlin.test.assertEquals

class UserLookupRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val lookup = mockk<UserLookup>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(READER_ROLE))

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.WRITE_PER_CLIENT) {
        val routes = UserLookupRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.LICENSES_MANAGE), READER_ROLE to setOf(Permission.LICENSES_READ))),
            lookup,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = ApiRateGuard.WRITE_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private val product = UserProfile.ProductRef(7, "aqua", "Aqua")
    private val held = UserProfile.Held(90, product, LicenseSource.MANUAL, LicenseStatus.ACTIVE, false, null, true)

    @Test
    fun `a caller with only licenses-manage is 403 on both reads, audited as a read denial with the actor`() = testApplication {
        roles = MemberRoles.Member(setOf(MANAGER_ROLE))
        serve()

        val statuses = listOf(call(HttpMethod.Get, "$USERS/$MEMBER").status, call(HttpMethod.Get, "/api/v1/admin/licenses/90").status)

        assertEquals(listOf(HttpStatusCode.Forbidden, HttpStatusCode.Forbidden), statuses)
        assertEquals(List(2) { StaffAuditAction.API_READ_DENIED }, trail.events.map { it.action })
        assertEquals(setOf(STAFF), trail.events.map { it.actorId }.toSet())
        assertEquals(setOf("missing_permission"), trail.events.map { it.detail }.toSet())
        assertEquals(listOf("/api/v1/admin/users/{userId}", "/api/v1/admin/licenses/{licenseId}"), trail.events.map { it.path })
        coVerify(exactly = 0) { lookup.profile(any(), any(), any(), any()) }
        coVerify(exactly = 0) { lookup.license(any(), any(), any(), any()) }
    }

    @Test
    fun `an unsigned or replayed read is 401 and audited as a read rejection`() = testApplication {
        serve()
        coEvery { lookup.profile(any(), any(), any(), any()) } returns UserProfile(MEMBER, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        val unsigned = call(HttpMethod.Get, "$USERS/$MEMBER", signed = false)
        val first = call(HttpMethod.Get, "$USERS/$MEMBER")
        val replay = call(HttpMethod.Get, "$USERS/$MEMBER")

        assertEquals(listOf(HttpStatusCode.Unauthorized, HttpStatusCode.OK, HttpStatusCode.Unauthorized), listOf(unsigned, first, replay).map { it.status })
        assertEquals(List(2) { StaffAuditAction.API_READ_REJECTED }, trail.events.map { it.action })
        assertEquals(listOf("unknown_key", "replay"), trail.events.map { it.detail })
    }

    @Test
    fun `a lookup passes the actor and roles to the service and answers an uncached profile with string ids`() = testApplication {
        serve()
        coEvery { lookup.profile(any(), any(), any(), any()) } returns
            UserProfile(MEMBER, listOf(held), emptyList(), emptyList(), emptyList(), emptyList())

        val response = call(HttpMethod.Get, "$USERS/$MEMBER")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        coVerify(exactly = 1) { lookup.profile(Actor.Staff(STAFF), setOf(READER_ROLE), MEMBER, "/api/v1/admin/users/{userId}") }
        assertEquals(
            """{"userId":"$MEMBER","licenses":[{"licenseId":"90","product":{"id":"7","slug":"aqua","name":"Aqua"},"source":"MANUAL",""" +
                """"status":"ACTIVE","staffSuspended":false,"expiresAt":null,"granting":true}],""" +
                """"shared":[],"received":[],"punishments":[],"tickets":[]}""",
            response.bodyAsText(),
        )
    }

    @Test
    fun `profile and license reads use the signed ids even when the query names other records`() = testApplication {
        serve()
        coEvery { lookup.profile(any(), any(), any(), any()) } returns UserProfile(MEMBER, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        coEvery { lookup.license(any(), any(), any(), any()) } returns LicenseDetail(MEMBER, held, emptyList())

        val profile = call(HttpMethod.Get, "$USERS/$MEMBER", query = "?userId=333")
        val license = call(HttpMethod.Get, "/api/v1/admin/licenses/90", query = "?licenseId=91")

        assertEquals(HttpStatusCode.OK, profile.status)
        assertEquals(HttpStatusCode.OK, license.status)
        coVerify(exactly = 1) { lookup.profile(Actor.Staff(STAFF), setOf(READER_ROLE), MEMBER, any()) }
        coVerify(exactly = 1) { lookup.license(Actor.Staff(STAFF), setOf(READER_ROLE), 90L, any()) }
    }

    @Test
    fun `a license detail answers the holder and the grants, an unknown license is 404`() = testApplication {
        serve()
        coEvery { lookup.license(any(), any(), 90, any()) } returns LicenseDetail(MEMBER, held, emptyList())
        coEvery { lookup.license(any(), any(), 91, any()) } returns null

        val found = call(HttpMethod.Get, "/api/v1/admin/licenses/90")
        val missing = call(HttpMethod.Get, "/api/v1/admin/licenses/91")

        assertEquals(HttpStatusCode.OK, found.status)
        assertEquals(true, found.bodyAsText().startsWith("""{"holderId":"$MEMBER","license":{"licenseId":"90""""))
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("""{"error":"not_found"}""", missing.bodyAsText())
    }

    @Test
    fun `past the per-client budget a read is 429 and audited as rate_limited`() = testApplication {
        serve(perClient = 1)
        coEvery { lookup.profile(any(), any(), any(), any()) } returns UserProfile(MEMBER, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        val first = call(HttpMethod.Get, "$USERS/$MEMBER")
        val second = call(HttpMethod.Get, "$USERS/$MEMBER")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
        coVerify(exactly = 1) { lookup.profile(any(), any(), any(), any()) }
    }

    @Test
    fun `a bad id is 400 naming it and the service is not reached`() = testApplication {
        serve()

        val user = call(HttpMethod.Get, "$USERS/abc")
        val license = call(HttpMethod.Get, "/api/v1/admin/licenses/-5")

        assertEquals("""{"error":"invalid_field","field":"userId"}""", user.bodyAsText())
        assertEquals("""{"error":"invalid_field","field":"licenseId"}""", license.bodyAsText())
        coVerify(exactly = 0) { lookup.profile(any(), any(), any(), any()) }
        coVerify(exactly = 0) { lookup.license(any(), any(), any(), any()) }
    }

    private companion object {
        const val MANAGER_ROLE = 10L
        const val READER_ROLE = 11L
        const val MEMBER = 222222222222222222L
        const val USERS = "/api/v1/admin/users"
    }
}
