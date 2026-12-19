package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.app.ServiceRoutes
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.AccessPolicy
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.punishment.BlacklistLookup
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.subuser.RemoveResult
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketQueue
import gg.aquatic.bot.testkit.FakeButtonMessages
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import gg.aquatic.bot.ticket.NewTicket
import gg.aquatic.bot.ticket.OpenResult
import gg.aquatic.bot.ticket.SupportPriority
import gg.aquatic.bot.ticket.TicketStore
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.mockk.mockk
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The signed license and lookup routes on a real database, with the services the application wires. */
@Tag("integration")
class LicenseAdminApiIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val apiClock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val staffTrail = RecordingAuditTrail()
    private val reconcile = ReconcileTrigger { fixture.reconciled += it }
    private val holder = 1000L
    private val subuser = 2000L
    private val other = 3000L

    private val licenses = LicenseService(
        fixture.audited,
        fixture.licenses,
        fixture.policies,
        LicenseCascade(fixture.grants, fixture.policies, fixture.dms, reconcile, LicenseInactiveListener.None, clock),
        clock,
    )
    private val subusers = SubuserService(
        fixture.database,
        fixture.audited,
        fixture.licenses,
        fixture.policies,
        fixture.grants,
        BlacklistLookup { _, _ -> false },
        FakeButtonMessages(),
        fixture.dms,
        reconcile,
        clock,
    )
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(reconcile, fixture.dms, LicenseInactiveListener.None),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val priority = SupportPriority(fixture.licenses, fixture.grants, fixture.policies)
    private val tickets = TicketStore(fixture.database, priority, punishments, 100, clock)
    private val lookup = UserLookup(fixture.database, fixture.licenses, fixture.grants, punishments, fixture.policies, staffTrail, clock)

    private fun ApplicationTestBuilder.serve() {
        val routes = ServiceRoutes.create(
            ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.LICENSES_READ, Permission.LICENSES_MANAGE))),
            ProductService(fixture.audited),
            licenses,
            subusers,
            lookup,
            mockk<TicketQueue>(),
            mockk<PunishmentService>(),
            mockk<MemberStandings>(),
            mockk<AuditQuery>(),
            mockk<StaffLists>(),
            mockk<ReviewSearch>(),
            mockk<ReviewModeration>(),
            mockk<ReviewImporter>(),
            mockk<MemberSearch>(),
            ProductCatalog(fixture.database),
            RejectionAudit(staffTrail, apiClock),
            staffTrail,
            null,
            AssetAdminServices(mockk(), mockk(), mockk(), mockk(), 1L),
            trustProxy = false,
            clock = apiClock,
        )
        application { routing { routes.forEach { with(it) { install() } } } }
    }

    private fun held(user: Long): List<License> = runBlocking { fixture.database.transaction { fixture.licenses.readOf(this, user) } }

    private fun history(licenseId: Long): List<AuditEntry> =
        runBlocking { AuditLog(fixture.database).history(AuditTarget(AuditTargetKind.LICENSE, licenseId)) }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `a grant over the API stores a manual license with the expiry and audits the staff member and the reason`() = testApplication {
        serve()
        fixture.product()

        val response = call(HttpMethod.Post, "$USERS/$holder/licenses/crates", """{"reason":"bought on the website","duration":"30d"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        val license = held(holder).single()
        assertEquals(clock.instant().plus(Duration.ofDays(30)), license.expiresAt)
        assertEquals(license.id.toString(), json(response.bodyAsText()).getValue("license").jsonObject.getValue("licenseId").jsonPrimitive.content)
        val entry = history(license.id).single { it.action.value == "license.create" }
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("bought on the website", entry.reason)
    }

    @Test
    fun `a revoke over the API suspends the license, ends the subuser grant and audits the staff member`() = testApplication {
        serve()
        val product = fixture.product()
        val license = fixture.license(product, holder, null)
        fixture.subuser(license.id, subuser)

        val response = call(HttpMethod.Post, "$USERS/$holder/licenses/crates/revoke", """{"reason":"chargeback confirmed"}""")

        assertEquals("""{"licensesRevoked":1,"subusersEnded":1}""", response.bodyAsText())
        val stored = held(holder).single()
        assertEquals(LicenseStatus.REVOKED, stored.status)
        assertTrue(stored.staffSuspended)
        assertEquals(mapOf(subuser to "ENDED"), fixture.grantStatuses(license.id))
        val entry = history(license.id).single { it.action.value == "license.revoke" }
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("chargeback confirmed", entry.reason)
    }

    @Test
    fun `an extend over the API moves the expiry from the old expiry and audits the staff member`() = testApplication {
        serve()
        val product = fixture.product()
        val expiry = clock.instant().plus(Duration.ofDays(30))
        val license = fixture.license(product, holder, expiry)

        val response = call(HttpMethod.Post, "$USERS/$holder/licenses/crates/extend", """{"reason":"goodwill after an outage","duration":"7d"}""")

        val moved = expiry.plus(Duration.ofDays(7))
        assertEquals("""{"licenseId":"${license.id}","expiresAt":"$moved"}""", response.bodyAsText())
        assertEquals(moved, held(holder).single().expiresAt)
        val entry = history(license.id).single { it.action.value == "license.set_expiry" }
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("goodwill after an outage", entry.reason)
    }

    @Test
    fun `a subuser removal over the API ignores the holder's exhausted quota and is audited under the staff member`() = testApplication {
        serve()
        val product = fixture.product()
        val staff = Actor.Staff(STAFF)
        runBlocking { fixture.audited.write(staff, checkNotNull(Reason.parse("setup"))) { fixture.policies.set(it, product, AccessPolicy(swapLimit = 1)) } }
        val license = fixture.license(product, holder, null)
        fixture.subuser(license.id, subuser)
        fixture.subuser(license.id, other)
        assertIs<RemoveResult.Removed>(runBlocking { subusers.remove(holder, product, subuser) })
        assertIs<RemoveResult.QuotaReached>(runBlocking { subusers.remove(holder, product, other) })

        val response = call(HttpMethod.Delete, "$USERS/$holder/licenses/crates/subusers/$other", """{"reason":"access was resold"}""")

        assertEquals("""{"hadAccess":true}""", response.bodyAsText())
        assertEquals(mapOf(subuser to "ENDED", other to "ENDED"), fixture.grantStatuses(license.id))
        val entry = history(license.id).last { it.action.value == "subuser.end" }
        assertEquals(staff, entry.actor)
        assertEquals("access was resold", entry.reason)
    }

    @Test
    fun `granting the acting staff member their own license is 403 self_action and writes nothing`() = testApplication {
        serve()
        fixture.product()

        val response = call(HttpMethod.Post, "$USERS/$STAFF/licenses/crates", """{"reason":"for myself","duration":"30d"}""", actor = STAFF)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("""{"error":"self_action"}""", response.bodyAsText())
        assertEquals(emptyList(), held(STAFF))
        assertEquals(emptyList(), staffTrail.events)
    }

    @Test
    fun `a lookup carries licenses, both grant directions, active punishments and that member's newest tickets and nothing private`() = testApplication {
        serve()
        val product = fixture.product()
        val tags = fixture.product("tags")
        val staff = Actor.Staff(STAFF)
        val reason = checkNotNull(Reason.parse("because tests"))
        val own = fixture.license(product, holder, clock.instant().plus(Duration.ofDays(30)))
        fixture.subuser(own.id, subuser)
        fixture.subuser(fixture.license(tags, other, null).id, holder, SubuserStatus.ACTIVE)
        val warn = assertIs<PunishResult.Created>(
            runBlocking { punishments.create(staff, reason, PunishmentRequest(holder, PunishmentType.WARN, tags, null)) },
        ).punishment
        val pardoned = assertIs<PunishResult.Created>(
            runBlocking { punishments.create(staff, reason, PunishmentRequest(holder, PunishmentType.MUTE, null, null)) },
        ).punishment
        runBlocking { punishments.pardon(staff, reason, pardoned.id) }
        val mine = assertIs<OpenResult.Opened>(
            runBlocking { tickets.open(NewTicket(holder, product, "1.21.4", "Paper", "4.2.0", "https://logs.example/secret")) },
        ).ticket
        assertIs<OpenResult.Opened>(runBlocking { tickets.open(NewTicket(other, product, "1.21.4", "Paper", "4.2.0", null)) })

        val response = call(HttpMethod.Get, "$USERS/$holder")

        assertEquals(HttpStatusCode.OK, response.status)
        val text = response.bodyAsText()
        val body = json(text)
        assertEquals(holder.toString(), body.getValue("userId").jsonPrimitive.content)
        assertEquals(own.id.toString(), body.getValue("licenses").jsonArray.single().jsonObject.getValue("licenseId").jsonPrimitive.content)
        assertEquals(subuser.toString(), body.getValue("shared").jsonArray.single().jsonObject.getValue("memberId").jsonPrimitive.content)
        assertEquals(other.toString(), body.getValue("received").jsonArray.single().jsonObject.getValue("memberId").jsonPrimitive.content)
        assertEquals(listOf(warn.id.toString()), body.getValue("punishments").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals(listOf(mine.id.toString()), body.getValue("tickets").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        for (hidden in listOf("logLink", "logs.example", "email", "payment")) assertFalse(hidden in text, hidden)
        val access = staffTrail.events.single()
        assertEquals(StaffAuditAction.USER_LOOKUP, access.action)
        assertEquals(STAFF, access.actorId)
        assertEquals(holder, access.subjectId)
    }

    @Test
    fun `the detail of an unknown license is 404 and records no access`() = testApplication {
        serve()

        val response = call(HttpMethod.Get, "/api/v1/admin/licenses/987654")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(emptyList(), staffTrail.events)
    }

    private companion object {
        const val ROLE = 10L
        const val USERS = "/api/v1/admin/users"
    }
}
