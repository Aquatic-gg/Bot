package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.lookup.MemberMatch
import gg.aquatic.bot.lookup.MemberSearch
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
import kotlin.test.assertTrue

class MemberSearchRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val search = mockk<MemberSearch>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(READER_ROLE))

    private fun ApplicationTestBuilder.serve() {
        val routes = MemberSearchRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(READER_ROLE to setOf(Permission.LICENSES_READ), OTHER_ROLE to setOf(Permission.TICKETS_READ))),
            search,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.READ_PER_CLIENT, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noSearch() = coVerify(exactly = 0) { search.search(any(), any(), any(), any()) }

    @Test
    fun `without licenses-read a search is 403 and audited as a read denial`() = testApplication {
        roles = MemberRoles.Member(setOf(OTHER_ROLE))
        serve()

        val response = call(HttpMethod.Post, SEARCH, """{"query":"sam"}""")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        noSearch()
    }

    @Test
    fun `a query under three or over thirty-two characters, blank or with control characters is 400 naming query`() = testApplication {
        serve()
        val bodies = listOf(
            """{"query":"sa"}""",
            """{"query":"  sa  "}""",
            """{"query":"${"x".repeat(33)}"}""",
            """{"query":"   "}""",
            """{"query":"sa\u0007m"}""",
            "{}",
            """{"query":5}""",
        )

        for (body in bodies) {
            val response = call(HttpMethod.Post, SEARCH, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("""{"error":"invalid_field","field":"query"}""", response.bodyAsText(), body)
        }
        noSearch()
    }

    @Test
    fun `an unknown field or a reason is 400 and the query in the url is ignored`() = testApplication {
        serve()

        for ((body, field) in listOf("""{"query":"sam","limit":5}""" to "limit", """{"query":"sam","reason":"x"}""" to "reason")) {
            val response = call(HttpMethod.Post, SEARCH, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), body)
        }
        val inUrl = call(HttpMethod.Post, SEARCH, "{}", query = "?query=samuel")
        assertEquals(HttpStatusCode.BadRequest, inUrl.status)
        noSearch()
    }

    @Test
    fun `the trimmed query comes from the body, ids are strings and every documented key is rendered`() = testApplication {
        serve()
        val at = Instant.parse("2026-02-01T10:00:00Z")
        coEvery { search.search(any(), any(), any(), any()) } returns listOf(
            MemberMatch(123456789012345678, "Sam", "https://cdn.example/a.png", at),
            MemberMatch(5, null, null, null),
        )

        val response = call(HttpMethod.Post, SEARCH, """{"query":"  sam "}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        assertEquals(
            """{"members":[{"id":"123456789012345678","name":"Sam","avatarUrl":"https://cdn.example/a.png","lastActivityAt":"2026-02-01T10:00:00Z"},""" +
                """{"id":"5","name":null,"avatarUrl":null,"lastActivityAt":null}]}""",
            response.bodyAsText(),
        )
        coVerify(exactly = 1) { search.search(Actor.Staff(STAFF), setOf(READER_ROLE), "sam", SEARCH) }
    }

    @Test
    fun `no match is an empty list and an unavailable Discord is 503 discord_unavailable`() = testApplication {
        serve()
        coEvery { search.search(any(), any(), "nobody", any()) } returns emptyList()
        coEvery { search.search(any(), any(), "samuel", any()) } returns null

        val none = call(HttpMethod.Post, SEARCH, """{"query":"nobody"}""")
        val down = call(HttpMethod.Post, SEARCH, """{"query":"samuel"}""")

        assertEquals("""{"members":[]}""", none.bodyAsText())
        assertEquals(HttpStatusCode.ServiceUnavailable, down.status)
        assertTrue(down.bodyAsText().contains("discord_unavailable"))
    }

    private companion object {
        const val READER_ROLE = 11L
        const val OTHER_ROLE = 12L
        const val SEARCH = "/api/v1/admin/users/search"
    }
}
