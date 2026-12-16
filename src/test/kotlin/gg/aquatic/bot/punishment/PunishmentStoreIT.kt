package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reconcile.AccessBlock
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class PunishmentStoreIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val holder = 1000L
    private val subuser = 2000L
    private val store = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val sweep = PunishmentSweep(store)

    private fun create(type: PunishmentType, product: Long? = null, duration: Duration? = null, user: Long = holder) =
        runBlocking { store.create(staff, reason, PunishmentRequest(user, type, product, duration)) }

    private fun blocks(): List<AccessBlock> = runBlocking { fixture.database.transaction { store.all() } }

    private fun auditActions(): List<String> = runBlocking {
        fixture.database.transaction { AuditTable.selectAll().map { it[AuditTable.action] } }
    }

    private fun endKind(id: Long): String? = runBlocking {
        fixture.database.transaction { PunishmentTable.selectAll().where { PunishmentTable.id eq id }.single()[PunishmentTable.endKind] }
    }

    private suspend fun erase(): Long {
        val privacy = ErasureService(fixture.database, clock)
        val before = assertNotNull(fixture.database.transaction { Subjects.existing(this, holder) })
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(holder), staff.discordUserId, reviewed = true))
        return before
    }

    private suspend fun assertUnlinked() {
        assertNull(fixture.database.transaction { Subjects.existing(this, holder) })
        assertEquals(0L, fixture.database.transaction { store.historyOf(this, holder, 10).second })
    }

    @Test
    fun `erasure removes an expired unswept blacklist with its payment`() = runBlocking {
        val payment = PaymentRef(Marketplace.BUILTBYBIT, "74-5")
        val request = PunishmentRequest(holder, PunishmentType.BLACKLIST, duration = Duration.ofHours(1), payment = payment)
        val id = assertIs<PunishResult.Created>(store.create(staff, reason, request)).punishment.id
        clock.advance(Duration.ofHours(1))
        erase()
        assertFalse(store.blocks(payment))
        assertFalse(store.lapse(id))
        assertUnlinked()
    }

    @Test
    fun `lapse audits the original subject and releases the erased identity`() = runBlocking {
        val result = store.create(staff, reason, PunishmentRequest(holder, PunishmentType.LICENSE_SUSPEND, duration = Duration.ofDays(1)))
        val id = assertIs<PunishResult.Created>(result).punishment.id
        val before = erase()
        assertEquals(listOf(AccessBlock(holder, null)), blocks())
        clock.advance(Duration.ofDays(1))
        assertTrue(store.lapse(id))
        assertUnlinked()
        val target = AuditTarget(AuditTargetKind.USER, before)
        val entry = AuditLog(fixture.database).history(target).single { it.action.value == "punishment.lapse" }
        assertEquals(before, entry.affectedSubject)
    }

    @Test
    fun `extending and pardoning a retained blacklist never relinks the erased member`() = runBlocking {
        val payment = PaymentRef(Marketplace.BUILTBYBIT, "74-5")
        val request = PunishmentRequest(holder, PunishmentType.BLACKLIST)
        val id = assertIs<PunishResult.Created>(store.create(staff, reason, request)).punishment.id
        val before = erase()
        assertTrue(store.blocks(holder, null))
        assertEquals(PunishResult.PaymentAdded(id), store.create(staff, reason, request.copy(payment = payment)))
        assertTrue(store.blocks(payment))
        assertNull(fixture.database.transaction { Subjects.existing(this, holder) })
        assertIs<PunishResult.Pardoned>(store.pardon(staff, reason, id))
        assertFalse(store.blocks(payment))
        assertUnlinked()
        val target = AuditTarget(AuditTargetKind.USER, before)
        val actions = AuditLog(fixture.database).history(target).map { it.action.value }
        assertTrue("punishment.payment" in actions)
        assertTrue("punishment.pardon" in actions)
    }

    @Test
    fun `an unswept expired mute ignores other members and other types`() = runBlocking<Unit> {
        create(PunishmentType.MUTE, duration = Duration.ofHours(1))
        create(PunishmentType.MUTE, duration = Duration.ofDays(1), user = subuser)
        create(PunishmentType.TICKET_BAN, duration = Duration.ofDays(2))
        clock.advance(Duration.ofHours(1))

        assertNull(store.remainingMute(holder))
        assertEquals(Duration.ofHours(23), store.remainingMute(subuser))
    }

    @Test
    fun `a suspension blocks the holder and lapses by itself, and holder and subuser are reconciled both ways`() {
        val product = fixture.product()
        val license = fixture.license(product, holder, null)
        fixture.subuser(license.id, subuser)

        val created = assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND, duration = Duration.ofDays(1)))

        assertEquals(listOf(AccessBlock(holder, null)), blocks())
        assertEquals(1, created.subusers)
        assertEquals(setOf(holder, subuser), fixture.reconciled.toSet())
        assertEquals(1, fixture.dms.to(subuser).size)

        fixture.reconciled.clear()
        clock.advance(Duration.ofDays(1).plusSeconds(1))
        assertEquals(emptyList(), blocks())
        runBlocking { sweep.run() }

        assertEquals("LAPSED", endKind(created.punishment.id))
        assertEquals(setOf(holder, subuser), fixture.reconciled.toSet())
        runBlocking { sweep.run() }
        assertEquals(2, fixture.reconciled.size)
        assertTrue("punishment.lapse" in auditActions())
    }

    @Test
    fun `the per-member seam reads only the asked members' active withholding punishments among other members' rows`() {
        create(PunishmentType.LICENSE_SUSPEND, user = holder)
        create(PunishmentType.BLACKLIST, user = holder + 1)
        create(PunishmentType.BLACKLIST, product = fixture.product(), user = holder + 2)
        create(PunishmentType.WARN, user = holder + 3)

        val seen = runBlocking { fixture.database.transaction { store.of(listOf(holder, holder + 3)) to store.of(listOf(holder + 1, holder + 2)).toSet() } }

        assertEquals(listOf(AccessBlock(holder, null)), seen.first)
        assertEquals(2, seen.second.size)
        assertEquals(emptyList(), runBlocking { fixture.database.transaction { store.of(listOf(holder + 9)) } })
    }

    @Test
    fun `a suspension or blacklist announces each granting license once, never one that was blocked or not granting already`() {
        val crates = fixture.product("crates")
        val menus = fixture.product("menus")
        val first = fixture.license(crates, holder, null)
        val second = fixture.license(menus, holder, null)
        val expired = fixture.license(menus, holder, clock.instant().minusSeconds(60))

        create(PunishmentType.LICENSE_SUSPEND, product = crates)

        assertEquals(listOf(first.id), fixture.inactive.toList())

        create(PunishmentType.BLACKLIST)

        assertEquals(listOf(first.id, second.id), fixture.inactive.toList())
        assertTrue(expired.id !in fixture.inactive)

        create(PunishmentType.BLACKLIST, product = crates)
        assertEquals(listOf(first.id, second.id), fixture.inactive.toList())
    }

    @Test
    fun `staff cannot pardon their own punishment, another staff member can`() {
        val created = assertIs<PunishResult.Created>(create(PunishmentType.BLACKLIST, user = staff.discordUserId))

        assertEquals(PunishResult.SelfPardon, runBlocking { store.pardon(staff, reason, created.punishment.id) })
        assertNull(endKind(created.punishment.id))
        assertIs<PunishResult.Pardoned>(runBlocking { store.pardon(Actor.Staff(222L), reason, created.punishment.id) })
    }

    @Test
    fun `warn and mute announce no license`() {
        fixture.license(fixture.product(), holder, null)

        create(PunishmentType.WARN)
        create(PunishmentType.MUTE, duration = Duration.ofDays(1))

        assertEquals(emptyList(), fixture.inactive.toList())
    }

    @Test
    fun `a product scoped suspension blocks that product and reaches only the subusers of that product's licenses`() {
        val crates = fixture.product("crates")
        val menus = fixture.product("menus")
        val cratesLicense = fixture.license(crates, holder, null)
        val menusLicense = fixture.license(menus, holder, null)
        fixture.subuser(cratesLicense.id, subuser)
        fixture.subuser(menusLicense.id, subuser + 1)

        val created = assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND, product = crates))

        assertEquals(listOf(AccessBlock(holder, crates)), blocks())
        assertEquals(1, created.subusers)
        assertEquals(setOf(holder, subuser), fixture.reconciled.toSet())
    }

    @Test
    fun `warn, mute and ticket ban block nobody and reconcile nobody`() {
        val license = fixture.license(fixture.product(), holder, null)
        fixture.subuser(license.id, subuser)

        listOf(PunishmentType.WARN, PunishmentType.MUTE, PunishmentType.TICKET_BAN).forEach {
            assertIs<PunishResult.Created>(create(it, duration = Duration.ofDays(1)))
        }

        assertEquals(emptyList(), blocks())
        assertEquals(emptyList(), fixture.reconciled)
        assertEquals(emptyList(), fixture.dms.attempts.toList())
    }

    @Test
    fun `the ticket ban seam answers for the user, the product scope and the clock`() {
        val crates = fixture.product("crates")
        val menus = fixture.product("menus")
        create(PunishmentType.TICKET_BAN, product = crates, duration = Duration.ofDays(1))

        fun active(product: Long?) = runBlocking { store.activeOf(holder, product, PunishmentType.TICKET_BAN) }
        assertNotNull(active(crates))
        assertNull(active(menus))
        assertNull(active(null))
        assertNull(runBlocking { store.activeOf(holder + 1, crates, PunishmentType.TICKET_BAN) })
        assertNull(runBlocking { store.activeOf(holder, crates, PunishmentType.MUTE) })
        clock.advance(Duration.ofDays(2))
        assertNull(active(crates))
    }

    @Test
    fun `a pardon restores access at once and a second pardon, or one of a stranger, changes nothing`() {
        val license = fixture.license(fixture.product(), holder, null)
        fixture.subuser(license.id, subuser)
        val id = assertIs<PunishResult.Created>(create(PunishmentType.BLACKLIST)).punishment.id
        fixture.reconciled.clear()

        val pardoned = assertIs<PunishResult.Pardoned>(runBlocking { store.pardon(staff, reason, id) })

        assertEquals(PunishmentEndKind.PARDONED, pardoned.punishment.endKind)
        assertNotNull(pardoned.punishment.endedAt)
        assertEquals(emptyList(), blocks())
        assertEquals(setOf(holder, subuser), fixture.reconciled.toSet())
        assertEquals("PARDONED", endKind(id))
        assertEquals(PunishResult.NotActive, runBlocking { store.pardon(staff, reason, id) })
        assertEquals(PunishResult.NotFound, runBlocking { store.pardon(staff, reason, id + 99) })
        assertEquals(1, auditActions().count { it == "punishment.pardon" })
    }

    @Test
    fun `a lapse after a pardon, and a pardon after a lapse, each leave one ending and one reconcile`() {
        val license = fixture.license(fixture.product(), holder, null)
        fixture.subuser(license.id, subuser)
        val pardoned = assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND, duration = Duration.ofHours(1))).punishment.id
        runBlocking { store.pardon(staff, reason, pardoned) }
        fixture.reconciled.clear()

        clock.advance(Duration.ofHours(2))
        runBlocking { sweep.run() }

        assertEquals("PARDONED", endKind(pardoned))
        assertEquals(emptyList(), fixture.reconciled)

        val lapsed = assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND, duration = Duration.ofHours(1))).punishment.id
        clock.advance(Duration.ofHours(2))
        runBlocking { sweep.run() }

        assertEquals("LAPSED", endKind(lapsed))
        assertEquals(PunishResult.NotActive, runBlocking { store.pardon(staff, reason, lapsed) })
        assertEquals("LAPSED", endKind(lapsed))
    }

    @Test
    fun `the same punishment is not created twice while it is active, and is again once it has ended`() {
        val first = assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND)).punishment.id

        assertEquals(PunishResult.AlreadyActive(first), create(PunishmentType.LICENSE_SUSPEND))
        assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND, user = holder + 1))
        runBlocking { store.pardon(staff, reason, first) }
        assertIs<PunishResult.Created>(create(PunishmentType.LICENSE_SUSPEND))
    }

    @Test
    fun `a blacklist ends the user's pending invitations and keeps their active grants for the holder to see lapse`() {
        val license = fixture.license(fixture.product(), holder, null)
        fixture.subuser(license.id, subuser, SubuserStatus.PENDING)

        create(PunishmentType.BLACKLIST, user = subuser)

        assertEquals(mapOf(subuser to "ENDED"), fixture.grantStatuses(license.id))
    }

    @Test
    fun `creating for an unknown product writes nothing`() {
        assertEquals(PunishResult.UnknownProduct, create(PunishmentType.LICENSE_SUSPEND, product = 9999))

        assertEquals(emptyList(), blocks())
        assertEquals(emptyList(), auditActions().filter { it.startsWith("punishment.") })
    }

    @Test
    fun `every change is audited with the reason`() {
        val id = assertIs<PunishResult.Created>(create(PunishmentType.WARN)).punishment.id
        runBlocking { store.pardon(staff, reason, id) }

        assertEquals(listOf("punishment.create", "punishment.pardon"), auditActions().filter { it.startsWith("punishment.") })
    }
}
