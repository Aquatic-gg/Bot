package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StaffPermissionRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val secret = "0123456789abcdef0123456789abcdef".toByteArray()
    private val trail = RecordingAuditTrail()
    private var lookup: () -> MemberRoles = { MemberRoles.Member(setOf(MANAGER_ROLE, VIEWER_ROLE)) }
    private var askedAbout: Long? = null

    private fun ApplicationTestBuilder.serve(
        perClient: Int = ApiRateGuard.WRITE_PER_CLIENT,
        total: Int = ApiRateGuard.WRITE_TOTAL,
        replayCapacity: Int = 10_000,
    ) {
        val routes = StaffPermissionRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to secret)), clock),
            ReplayGuard(clock, capacity = replayCapacity),
            StaffDirectory { userId ->
                askedAbout = userId
                lookup()
            },
            RolePermissions(
                mapOf(
                    MANAGER_ROLE to setOf(Permission.PRODUCTS_MANAGE, Permission.AUDIT_READ),
                    VIEWER_ROLE to setOf(Permission.DASHBOARD_VIEW),
                    TICKETS_ROLE to setOf(Permission.TICKETS_READ),
                    EVERYTHING_ROLE to Permission.entries.toSet(),
                    OTHERS_ROLE to Permission.entries.toSet() - Permission.TICKETS_READ,
                ),
            ),
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = total),
        )
        application { routing { with(routes) { install() } } }
    }

    private suspend fun ApplicationTestBuilder.call(
        signed: Boolean = true,
        timestamp: String = "1700000000",
        signature: String? = null,
    ): HttpResponse = client.get(PATH) {
        if (signed) {
            header(RequestSignature.KEY_HEADER, "site")
            header(RequestSignature.TIMESTAMP_HEADER, timestamp)
            header(RequestSignature.ACTOR_HEADER, STAFF.toString())
            header(
                RequestSignature.SIGNATURE_HEADER,
                signature ?: RequestSignature.sign(secret, timestamp, "GET", PATH, STAFF.toString(), ByteArray(0)),
            )
        }
    }

    @Test
    fun `a member gets the keys of every role they hold in enum order, for the queried user only`() = testApplication {
        serve()

        val response = call()

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertEquals(
            """{"userId":"$STAFF","permissions":["dashboard.view","products.manage","audit.read"]}""",
            response.bodyAsText(),
        )
        assertEquals(STAFF, askedAbout)
        assertEquals(emptyList(), trail.events)
    }

    @Test
    fun `a member whose roles carry no mapping, and someone not in the guild, get an empty list`() = testApplication {
        serve()

        lookup = { MemberRoles.Member(setOf(UNMAPPED_ROLE)) }
        val unmapped = call(timestamp = "1700000000")
        lookup = { MemberRoles.NotMember }
        val absent = call(timestamp = "1700000001")

        assertEquals(HttpStatusCode.OK, unmapped.status)
        assertEquals("""{"userId":"$STAFF","permissions":[]}""", unmapped.bodyAsText())
        assertEquals(HttpStatusCode.OK, absent.status)
        assertEquals("""{"userId":"$STAFF","permissions":[]}""", absent.bodyAsText())
    }

    @Test
    fun `tickets read is listed for a role mapped to it and for every key, and not for a role with every other key`() = testApplication {
        serve()

        lookup = { MemberRoles.Member(setOf(TICKETS_ROLE)) }
        val mapped = call(timestamp = "1700000000")
        lookup = { MemberRoles.Member(setOf(EVERYTHING_ROLE)) }
        val everything = call(timestamp = "1700000001")
        lookup = { MemberRoles.Member(setOf(OTHERS_ROLE)) }
        val others = call(timestamp = "1700000002")

        assertEquals("""{"userId":"$STAFF","permissions":["tickets.read"]}""", mapped.bodyAsText())
        assertTrue("\"tickets.read\"" in everything.bodyAsText())
        assertFalse("tickets.read" in others.bodyAsText())
    }

    @Test
    fun `the body never carries a role id`() = testApplication {
        serve()

        val body = call().bodyAsText()

        listOf(MANAGER_ROLE, VIEWER_ROLE).forEach { assertFalse(body.contains(it.toString()), "role $it leaked") }
    }

    @Test
    fun `Discord not answering, by result or by exception, is 503 discord_unavailable`() = testApplication {
        serve()

        lookup = { MemberRoles.Unavailable }
        val unavailable = call(timestamp = "1700000000")
        lookup = { error("gateway down") }
        val failing = call(timestamp = "1700000001")

        assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status)
        assertEquals("""{"error":"discord_unavailable"}""", unavailable.bodyAsText())
        assertEquals(HttpStatusCode.ServiceUnavailable, failing.status)
        assertEquals("""{"error":"discord_unavailable"}""", failing.bodyAsText())
    }

    @Test
    fun `an unsigned call is 401 and audited as a rejected read without an actor, and Discord is never asked`() = testApplication {
        serve()

        val response = call(signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("""{"error":"unauthenticated"}""", response.bodyAsText())
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertNull(entry.actorId)
        assertEquals("unknown_key", entry.detail)
        assertEquals("/api/v1/admin/permissions", entry.path)
        assertNull(askedAbout)
    }

    @Test
    fun `a wrong signature is 401 and audited`() = testApplication {
        serve()

        val response = call(signature = "0".repeat(64))

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(StaffAuditAction.API_READ_REJECTED, trail.events.single().action)
        assertNull(askedAbout)
    }

    @Test
    fun `a replayed call is 401 with the replay code and the second answer asks Discord no more`() = testApplication {
        serve()

        val first = call()
        askedAbout = null
        val second = call()

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.Unauthorized, second.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertEquals("replay", entry.detail)
        assertNull(askedAbout)
    }

    @Test
    fun `a call over the per-client limit is 429 with Retry-After, before any signature check`() = testApplication {
        serve(perClient = 1)

        val first = call()
        val second = call(signed = false)

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertNotNull(second.headers[HttpHeaders.RetryAfter])
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
    }

    @Test
    fun `a full replay memory is 503 unavailable and Discord is not asked`() = testApplication {
        serve(replayCapacity = 1)

        val first = call(timestamp = "1700000000")
        askedAbout = null
        val second = call(timestamp = "1700000001")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, second.status)
        assertEquals("""{"error":"unavailable"}""", second.bodyAsText())
        assertEquals(emptyList(), trail.events)
        assertNull(askedAbout)
    }

    @Test
    fun `a signed call over the total limit is 429 with Retry-After and Discord is not asked`() = testApplication {
        serve(total = 1)

        val first = call(timestamp = "1700000000")
        askedAbout = null
        val second = call(timestamp = "1700000001")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertNotNull(second.headers[HttpHeaders.RetryAfter])
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
        assertNull(askedAbout)
    }

    private companion object {
        const val PATH = "/api/v1/admin/permissions"
        const val STAFF = 123456789012345678L
        const val MANAGER_ROLE = 111111111111111111L
        const val VIEWER_ROLE = 222222222222222222L
        const val UNMAPPED_ROLE = 333333333333333333L
        const val TICKETS_ROLE = 444444444444444444L
        const val EVERYTHING_ROLE = 555555555555555555L
        const val OTHERS_ROLE = 666666666666666666L
    }
}
