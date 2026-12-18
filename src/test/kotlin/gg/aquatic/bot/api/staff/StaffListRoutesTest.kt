package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.license.LicenseCursor
import gg.aquatic.bot.license.LicenseFilter
import gg.aquatic.bot.license.LicenseSort
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.lookup.ActivePunishmentRow
import gg.aquatic.bot.lookup.LicenseRow
import gg.aquatic.bot.lookup.Page
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.SubuserRow
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.subuser.SubuserGrantFilter
import gg.aquatic.bot.subuser.SubuserStatus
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

class StaffListRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val lists = mockk<StaffLists>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(READER_ROLE))

    private val product = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )
    private val ref = UserProfile.ProductRef(7, "aqua", "Aqua")

    private fun ApplicationTestBuilder.serve() {
        coEvery { catalog.admin("aqua") } returns product
        coEvery { catalog.admin("ghost") } returns null
        coEvery { lists.licenses(any(), any(), any(), any(), any(), any(), any()) } returns Page(emptyList(), null)
        coEvery { lists.subusers(any(), any(), any(), any(), any(), any()) } returns Page(emptyList(), null)
        coEvery { lists.activePunishments(any(), any(), any(), any(), any()) } returns Page(emptyList(), null)
        val routes = StaffListRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(READER_ROLE to setOf(Permission.LICENSES_READ), MANAGER_ROLE to setOf(Permission.LICENSES_MANAGE))),
            lists,
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = ApiRateGuard.READ_PER_CLIENT, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noRead() {
        coVerify(exactly = 0) { lists.licenses(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { lists.subusers(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { lists.activePunishments(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a page over fifty is 400 naming limit and audited as limit_exceeded on every list, a limit under one is 400 too`() = testApplication {
        serve()

        for (path in PATHS) {
            for (body in listOf("""{"limit":51}""", """{"limit":0}""", """{"limit":"5"}""")) {
                val response = call(HttpMethod.Post, path, body)
                assertEquals(HttpStatusCode.BadRequest, response.status, "$path $body")
                assertEquals("""{"error":"invalid_field","field":"limit"}""", response.bodyAsText())
            }
        }
        assertEquals(List(PATHS.size) { "limit_exceeded" }, trail.events.map { it.detail })
        assertEquals(setOf(StaffAuditAction.API_READ_DENIED), trail.actions().toSet())
        noRead()
    }

    @Test
    fun `a page of fifty is answered and an empty list is an empty page`() = testApplication {
        serve()

        assertEquals("""{"licenses":[],"nextCursor":null}""", call(HttpMethod.Post, LICENSES, """{"limit":50}""").bodyAsText())
        assertEquals("""{"grants":[],"nextBefore":null}""", call(HttpMethod.Post, SUBUSERS, """{"limit":50}""").bodyAsText())
        assertEquals("""{"punishments":[],"nextBefore":null}""", call(HttpMethod.Post, PUNISHMENTS, "{}").bodyAsText())
        coVerify(exactly = 1) { lists.licenses(Actor.Staff(STAFF), setOf(READER_ROLE), LicenseFilter(), LicenseSort.NEWEST, null, 50, LICENSES) }
        coVerify(exactly = 1) { lists.activePunishments(Actor.Staff(STAFF), setOf(READER_ROLE), null, 25, PUNISHMENTS) }
    }

    @Test
    fun `an invalid field is 400 naming it and reads nothing`() = testApplication {
        serve()
        val cases = listOf(
            LICENSES to """{"email":"a@b.c"}""" to "email",
            LICENSES to """{"reason":"why"}""" to "reason",
            LICENSES to """{"product":"Bad Slug"}""" to "product",
            LICENSES to """{"state":"revoked"}""" to "state",
            LICENSES to """{"sort":"oldest"}""" to "sort",
            LICENSES to """{"holder":"0"}""" to "holder",
            LICENSES to """{"holder":5}""" to "holder",
            LICENSES to """{"cursor":"x:1"}""" to "cursor",
            LICENSES to """{"cursor":"e:5:1"}""" to "cursor",
            LICENSES to """{"sort":"expiry","cursor":"n:1"}""" to "cursor",
            LICENSES to """{"expiresBefore":"tomorrow"}""" to "expiresBefore",
            LICENSES to """{"expiresBefore":"1999-12-31T23:59:59Z"}""" to "expiresBefore",
            LICENSES to """{"expiresBefore":"2101-01-01T00:00:00Z"}""" to "expiresBefore",
            SUBUSERS to """{"grantee":"abc"}""" to "grantee",
            SUBUSERS to """{"before":"-1"}""" to "before",
            SUBUSERS to """{"cursor":"n:1"}""" to "cursor",
            PUNISHMENTS to """{"before":"abc"}""" to "before",
            PUNISHMENTS to """{"holder":"1"}""" to "holder",
        )

        for ((target, field) in cases) {
            val (path, body) = target
            val response = call(HttpMethod.Post, path, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, "$path $body")
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), "$path $body")
        }
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, LICENSES, "not json").status)
        noRead()
    }

    @Test
    fun `an unknown product is 404 on the license and subuser lists`() = testApplication {
        serve()

        for (path in listOf(LICENSES, SUBUSERS)) {
            val response = call(HttpMethod.Post, path, """{"product":"ghost"}""")
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("""{"error":"not_found"}""", response.bodyAsText())
        }
        noRead()
    }

    @Test
    fun `every filter and the cursor come from the signed body and a query string changes nothing`() = testApplication {
        serve()
        val expiry = "2030-01-01T00:00:00Z"

        val response = call(
            HttpMethod.Post, LICENSES,
            """{"product":"aqua","state":"suspended","holder":"222","expiresBefore":"$expiry","sort":"expiry","limit":4,"cursor":"e:1700000000000001:31"}""",
            query = "?holder=999&limit=50&state=active&cursor=n:5",
        )

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        coVerify(exactly = 1) {
            lists.licenses(
                Actor.Staff(STAFF), setOf(READER_ROLE),
                LicenseFilter(7L, LicenseState.SUSPENDED, 222L, Instant.parse(expiry)),
                LicenseSort.EXPIRY,
                LicenseCursor.Expiry(Instant.parse("2023-11-14T22:13:20.000001Z"), 31L),
                4, LICENSES,
            )
        }
    }

    @Test
    fun `a subuser filter and position reach the service as ids`() = testApplication {
        serve()

        call(HttpMethod.Post, SUBUSERS, """{"holder":"1","grantee":"2","product":"aqua","before":"40"}""", query = "?before=1")

        coVerify(exactly = 1) {
            lists.subusers(Actor.Staff(STAFF), setOf(READER_ROLE), SubuserGrantFilter(1L, 2L, 7L), 40L, 25, SUBUSERS)
        }
    }

    @Test
    fun `rows carry exactly the wire keys, no payment data, an erased holder or member is null`() = testApplication {
        serve()
        val at = Instant.parse("2026-02-03T04:05:06Z")
        coEvery { lists.licenses(any(), any(), any(), any(), any(), any(), any()) } returns Page(
            listOf(LicenseRow(9, null, ref, LicenseSource.MANUAL, LicenseStatus.ACTIVE, LicenseState.SUSPENDED, true, null, 2)),
            "n:9",
        )
        coEvery { lists.subusers(any(), any(), any(), any(), any(), any()) } returns Page(
            listOf(SubuserRow(4, 9, ref, null, 12, SubuserStatus.PENDING, at)),
            "4",
        )
        coEvery { lists.activePunishments(any(), any(), any(), any(), any()) } returns Page(
            listOf(
                ActivePunishmentRow(3, PunishmentType.MUTE, null, null, null, null, at, null),
                ActivePunishmentRow(2, PunishmentType.LICENSE_SUSPEND, 5, ref, "spam", Actor.System("sweep"), at, at),
                ActivePunishmentRow(1, PunishmentType.WARN, 6, null, "rude", Actor.Staff(STAFF), at, null),
            ),
            null,
        )

        val licenses = call(HttpMethod.Post, LICENSES, "{}").bodyAsText()
        val subusers = call(HttpMethod.Post, SUBUSERS, "{}").bodyAsText()
        val punishments = call(HttpMethod.Post, PUNISHMENTS, "{}").bodyAsText()

        val product = """{"id":"7","slug":"aqua","name":"Aqua"}"""
        assertEquals(
            """{"licenses":[{"licenseId":"9","holderId":null,"product":$product,"source":"MANUAL","status":"ACTIVE","state":"suspended",""" +
                """"staffSuspended":true,"expiresAt":null,"openSubusers":2}],"nextCursor":"n:9"}""",
            licenses,
        )
        assertEquals(
            """{"grants":[{"grantId":"4","licenseId":"9","product":$product,"holderId":null,"granteeId":"12","status":"PENDING",""" +
                """"since":"2026-02-03T04:05:06Z"}],"nextBefore":"4"}""",
            subusers,
        )
        val time = """"createdAt":"2026-02-03T04:05:06Z""""
        assertEquals(
            """{"punishments":[""" +
                """{"id":"3","type":"MUTE","memberId":null,"product":null,"reason":null,"issuer":null,$time,"expiresAt":null},""" +
                """{"id":"2","type":"LICENSE_SUSPEND","memberId":"5","product":$product,"reason":"spam","issuer":{"kind":"system","source":"sweep"},$time,"expiresAt":"2026-02-03T04:05:06Z"},""" +
                """{"id":"1","type":"WARN","memberId":"6","product":null,"reason":"rude","issuer":{"kind":"staff","userId":"$STAFF"},$time,"expiresAt":null}],"nextBefore":null}""",
            punishments,
        )
        for (text in listOf(licenses, subusers, punishments)) {
            for (word in listOf("payment", "email", "purchase", "subject")) assertFalse(word in text, word)
        }
    }

    @Test
    fun `without licenses-read each list is 403, audited as a read denial, and no list access is recorded`() = testApplication {
        roles = MemberRoles.Member(setOf(MANAGER_ROLE))
        serve()

        for (path in PATHS) assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, path, "{}").status, path)

        assertEquals(List(PATHS.size) { StaffAuditAction.API_READ_DENIED }, trail.actions())
        assertEquals(List(PATHS.size) { "missing_permission" }, trail.events.map { it.detail })
        assertEquals(List(PATHS.size) { STAFF }, trail.events.map { it.actorId })
        noRead()
    }

    @Test
    fun `an unsigned list call is 401 and audited as a read rejection`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, LICENSES, "{}", signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(listOf(StaffAuditAction.API_READ_REJECTED), trail.actions())
        noRead()
    }

    @Test
    fun `a failing list is 500 and does not leak the failure`() = testApplication {
        serve()
        coEvery { lists.activePunishments(any(), any(), any(), any(), any()) } throws IllegalStateException("database password is hunter2")

        val response = call(HttpMethod.Post, PUNISHMENTS, "{}")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }

    private companion object {
        const val READER_ROLE = 10L
        const val MANAGER_ROLE = 11L
        val LICENSES = ApiEndpoint.SEARCH_LICENSES.path
        val SUBUSERS = ApiEndpoint.SEARCH_SUBUSERS.path
        val PUNISHMENTS = ApiEndpoint.SEARCH_PUNISHMENTS.path
        val PATHS = listOf(LICENSES, SUBUSERS, PUNISHMENTS)
    }
}
