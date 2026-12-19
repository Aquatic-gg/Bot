package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.lookup.UserProfile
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
import gg.aquatic.bot.ticket.TicketPage
import gg.aquatic.bot.ticket.TicketQueue
import gg.aquatic.bot.ticket.TicketQueueFilter
import gg.aquatic.bot.ticket.TicketStatus
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TicketQueueRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val queue = mockk<TicketQueue>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(READER_ROLE))

    private val product = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )

    private fun ApplicationTestBuilder.serve() {
        coEvery { catalog.admin("aqua") } returns product
        coEvery { catalog.admin("ghost") } returns null
        every { queue.guildId } returns GUILD
        val routes = TicketQueueRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(READER_ROLE to setOf(Permission.TICKETS_READ), OTHER_ROLE to setOf(Permission.LICENSES_READ, Permission.AUDIT_READ))),
            queue,
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.READ_PER_CLIENT, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noList() = coVerify(exactly = 0) { queue.list(any(), any(), any(), any(), any(), any()) }

    @Test
    fun `without tickets-read a search is 403 and audited as a read denial`() = testApplication {
        roles = MemberRoles.Member(setOf(OTHER_ROLE))
        serve()

        val response = call(HttpMethod.Post, SEARCH, "{}")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        assertEquals("missing_permission", entry.detail)
        assertFalse(trail.actions().contains(StaffAuditAction.TICKET_LIST))
        noList()
    }

    @Test
    fun `a page over fifty is 400 naming limit and audited, a limit under one is 400 too`() = testApplication {
        serve()

        val over = call(HttpMethod.Post, SEARCH, """{"limit":51}""")
        val zero = call(HttpMethod.Post, SEARCH, """{"limit":0}""")

        for (response in listOf(over, zero)) {
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("""{"error":"invalid_field","field":"limit"}""", response.bodyAsText())
        }
        assertEquals("limit_exceeded", trail.events.single().detail)
        noList()
    }

    @Test
    fun `an unknown field, a bad state, id or time is 400 naming the field and an unknown product is 404`() = testApplication {
        serve()
        val cases = listOf(
            """{"email":"a@b.c"}""" to "email",
            """{"reason":"x"}""" to "reason",
            """{"state":"pending"}""" to "state",
            """{"state":"OPEN"}""" to "state",
            """{"category":"0"}""" to "category",
            """{"assignee":5}""" to "assignee",
            """{"before":"abc"}""" to "before",
            """{"id":"abc"}""" to "id",
            """{"id":"0"}""" to "id",
            """{"opener":"12x"}""" to "opener",
            """{"opener":5}""" to "opener",
            """{"product":"Bad Slug"}""" to "product",
            """{"olderThan":"yesterday"}""" to "olderThan",
            """{"olderThan":"1999-12-31T23:59:59Z"}""" to "olderThan",
            """{"olderThan":"2100-01-01T00:00:01Z"}""" to "olderThan",
        )

        for ((body, field) in cases) {
            val response = call(HttpMethod.Post, SEARCH, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), body)
        }
        val ghost = call(HttpMethod.Post, SEARCH, """{"product":"ghost"}""")
        assertEquals(HttpStatusCode.NotFound, ghost.status)
        noList()
    }

    @Test
    fun `the filter, limit and position come from the signed body only and an empty queue answers an empty page`() = testApplication {
        serve()
        coEvery { queue.list(any(), any(), any(), any(), any(), any()) } returns TicketPage(emptyList(), null)

        val response = call(
            HttpMethod.Post, SEARCH,
            """{"state":"closed","product":"aqua","category":"3","assignee":"4","olderThan":"2026-01-01T00:00:00Z","limit":10,"before":"99"}""",
            query = "?state=open&limit=50&before=3",
        )

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        assertEquals("""{"tickets":[],"nextBefore":null}""", response.bodyAsText())
        val filter = TicketQueueFilter(TicketQueueFilter.State.CLOSED, 7L, 3L, 4L, Instant.parse("2026-01-01T00:00:00Z"))
        coVerify(exactly = 1) { queue.list(Actor.Staff(STAFF), setOf(READER_ROLE), filter, 99L, 10, SEARCH) }
    }

    @Test
    fun `an id or an opener without a state searches every state, with a state it is kept`() = testApplication {
        serve()
        coEvery { queue.list(any(), any(), any(), any(), any(), any()) } returns TicketPage(emptyList(), null)

        for (body in listOf("""{"id":"41"}""", """{"opener":"900"}""", """{"id":"41","opener":"900","state":"any"}""")) {
            assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, SEARCH, body).status, body)
        }
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, SEARCH, """{"id":"42","state":"closed"}""").status)
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, SEARCH, """{"state":"any"}""").status)

        val anyState = TicketQueueFilter.State.ANY
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(anyState, ticketId = 41L), null, 25, SEARCH) }
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(anyState, openerId = 900L), null, 25, SEARCH) }
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(anyState, ticketId = 41L, openerId = 900L), null, 25, SEARCH) }
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(TicketQueueFilter.State.CLOSED, ticketId = 42L), null, 25, SEARCH) }
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(anyState), null, 25, SEARCH) }
    }

    @Test
    fun `an id search without tickets-read is 403 and never reaches the queue`() = testApplication {
        roles = MemberRoles.Member(setOf(OTHER_ROLE))
        serve()

        val response = call(HttpMethod.Post, SEARCH, """{"id":"41"}""")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        noList()
    }

    @Test
    fun `an unknown id answers 200 with an empty page`() = testApplication {
        serve()
        coEvery { queue.list(any(), any(), any(), any(), any(), any()) } returns TicketPage(emptyList(), null)

        val response = call(HttpMethod.Post, SEARCH, """{"id":"999999"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"tickets":[],"nextBefore":null}""", response.bodyAsText())
    }

    @Test
    fun `a row renders the documented keys and no content`() = testApplication {
        serve()
        val at = Instant.parse("2026-02-01T10:00:00Z")
        val entry = TicketPage.Entry(
            5, TicketStatus.OPEN, UserProfile.ProductRef(7, "aqua", "Aqua"), null,
            TicketPage.Member(null, null), TicketPage.Member(4, "Staffer"), at, at, 123L,
        )
        coEvery { queue.list(any(), any(), any(), any(), any(), any()) } returns TicketPage(listOf(entry), 5)

        val body = call(HttpMethod.Post, SEARCH, "{}").bodyAsText()

        assertTrue(body.contains(""""channelUrl":"https://discord.com/channels/$GUILD/123""""), body)
        assertTrue(body.contains(""""opener":{"userId":null,"displayName":null}"""), body)
        assertTrue(body.contains(""""assignee":{"userId":"4","displayName":"Staffer"}"""), body)
        assertTrue(body.contains(""""state":"open""""), body)
        assertTrue(body.endsWith(""""nextBefore":"5"}"""), body)
        coVerify(exactly = 1) { queue.list(any(), any(), TicketQueueFilter(), null, 25, SEARCH) }
    }

    private companion object {
        const val READER_ROLE = 11L
        const val OTHER_ROLE = 12L
        const val GUILD = 77L
        const val SEARCH = "/api/v1/admin/tickets/search"
    }
}
