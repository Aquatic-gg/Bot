package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseFilter
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseSort
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.subuser.SubuserGrantFilter
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class StaffListsIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val trail = RecordingAuditTrail()
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val lists = StaffLists(fixture.database, fixture.licenses, fixture.grants, punishments, trail, clock)
    private val roles = setOf(5L)

    @Test
    fun `a license page names the kinds of filter in the access record, never their values, and the rows carry state and open subusers`() {
        val crates = fixture.product("crates")
        val license = fixture.license(crates, 4242L, null)
        fixture.subuser(license.id, 777L, SubuserStatus.ACTIVE)

        val page = runBlocking {
            lists.licenses(staff, roles, LicenseFilter(productId = crates, state = LicenseState.ACTIVE, holderDiscordId = 4242L), LicenseSort.NEWEST, null, 25, PATH)
        }

        val row = page.rows.single()
        assertEquals(license.id, row.licenseId)
        assertEquals(4242L, row.holderId)
        assertEquals(LicenseState.ACTIVE, row.state)
        assertEquals(1L, row.openSubusers)
        assertEquals("crates", row.product.slug)
        assertNull(page.next)
        val event = trail.events.single()
        assertEquals(StaffAuditAction.LICENSE_LIST, event.action)
        assertEquals("product,state,holder", event.detail)
        assertNull(event.subjectId)
        assertTrue(Regex("^[a-z_,]*$").matches(event.detail))
    }

    @Test
    fun `a page over the limit hands back the next position and an erased holder is null in the license and grant rows`() {
        val crates = fixture.product("crates")
        fixture.license(crates, 1L, null)
        val erased = fixture.license(crates, 2L, null)
        fixture.license(crates, 3L, null)
        fixture.subuser(erased.id, 9L, SubuserStatus.ACTIVE)
        val privacy = ErasureService(fixture.database, clock)
        assertEquals(ErasureResult.ERASED, runBlocking { privacy.confirm(privacy.request(2L), staff.discordUserId, reviewed = true) })

        val first = runBlocking { lists.licenses(staff, roles, LicenseFilter(), LicenseSort.NEWEST, null, 2, PATH) }
        val second = runBlocking { lists.licenses(staff, roles, LicenseFilter(), LicenseSort.NEWEST, LicenseCursors.decode(checkNotNull(first.next), LicenseSort.NEWEST), 2, PATH) }

        assertEquals(2, first.rows.size)
        assertNull(first.rows[1].holderId)
        assertEquals(1, second.rows.size)
        assertNull(second.next)
        val grant = runBlocking { lists.subusers(staff, roles, SubuserGrantFilter(granteeDiscordId = 9L), null, 25, PATH) }
        assertNull(grant.rows.single().holderId)
        assertEquals(listOf("", "", "grantee"), trail.events.map { it.detail })
        assertEquals(StaffAuditAction.SUBUSER_LIST, trail.events.last().action)
    }

    @Test
    fun `an active punishment row carries reason and issuer, an erased member is null, and the access record has no filter kinds`() {
        val created = runBlocking {
            assertIs<PunishResult.Created>(punishments.create(staff, reason, PunishmentRequest(1L, PunishmentType.MUTE, null, null))).punishment.id
        }
        val erased = runBlocking {
            assertIs<PunishResult.Created>(punishments.create(staff, reason, PunishmentRequest(2L, PunishmentType.WARN, null, null))).punishment.id
        }
        val privacy = ErasureService(fixture.database, clock)
        assertEquals(ErasureResult.ERASED, runBlocking { privacy.confirm(privacy.request(2L), staff.discordUserId, reviewed = true) })

        val page = runBlocking { lists.activePunishments(staff, roles, null, 25, PATH) }

        assertEquals(listOf(erased, created), page.rows.map { it.id })
        assertNull(page.rows[0].memberId)
        assertEquals(1L, page.rows[1].memberId)
        assertEquals("because tests", page.rows[1].reason)
        assertEquals(staff, page.rows[1].issuer)
        val event = trail.events.single()
        assertEquals(StaffAuditAction.ACTIVE_PUNISHMENT_LIST, event.action)
        assertEquals("", event.detail)
    }

    private companion object {
        const val PATH = "/api/v1/admin/test/search"
    }
}
