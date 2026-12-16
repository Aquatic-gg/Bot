package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.staff.audit.DatabaseStaffAuditTrail
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.testkit.RecordingAuditTrail
import gg.aquatic.bot.ticket.NewTicket
import gg.aquatic.bot.ticket.OpenResult
import gg.aquatic.bot.ticket.SupportPriority
import gg.aquatic.bot.ticket.TicketStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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
class UserLookupIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val staff = Actor.Staff(111L)
    private val roles = setOf(7L, 8L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val member = 1000L
    private val other = 2000L
    private val subuser = 3000L
    private val trail = RecordingAuditTrail()
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener.None),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val priority = SupportPriority(fixture.licenses, fixture.grants, fixture.policies)
    private val tickets = TicketStore(fixture.database, priority, punishments, 100, clock)

    private fun lookup(with: StaffAuditTrail = trail) =
        UserLookup(fixture.database, fixture.licenses, fixture.grants, punishments, fixture.policies, with, clock)

    private fun profile(user: Long = member, with: StaffAuditTrail = trail) =
        runBlocking { lookup(with).profile(staff, roles, user, "/api/v1/admin/users/{userId}") }

    private fun punish(user: Long, type: PunishmentType, product: Long? = null, duration: Duration? = null) =
        assertIs<PunishResult.Created>(runBlocking { punishments.create(staff, reason, PunishmentRequest(user, type, product, duration)) }).punishment

    private fun open(user: Long, product: Long, logLink: String? = null) =
        assertIs<OpenResult.Opened>(runBlocking { tickets.open(NewTicket(user, product, "1.21.4", "Paper", "4.2.0", logLink)) }).ticket

    private fun subjects(): Int = runBlocking { fixture.database.transaction { SubjectTable.selectAll().count().toInt() } }

    @Test
    fun `delayed lookup records retain the old pseudonym without restoring an erased subject`() = runBlocking {
        val database = fixture.database
        val privacy = ErasureService(database, clock)
        val fallback = RecordingAuditTrail()
        val persisted = DatabaseStaffAuditTrail(fixture.audited, fallback)
        val license = fixture.license(fixture.product(), member, clock.instant())
        val subject = assertNotNull(database.transaction { Subjects.existing(this, member) })
        val reads = lookup()
        reads.profile(staff, roles, member, "/lookup")
        reads.punishments(staff, roles, member, "/history")
        reads.license(staff, roles, license.id, "/licenses/{id}")
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(member), staff.discordUserId, reviewed = true))
        trail.events.forEach { persisted.record(it) }
        lookup(persisted).profile(staff, roles, member, "/lookup")
        lookup(persisted).profile(staff, roles, member, "/lookup")
        persisted.stop()

        assertNull(database.transaction { Subjects.existing(this, member) })
        val entries = AuditLog(database).history(AuditTarget(AuditTargetKind.ACCESS, 0L))
        assertEquals(listOf(subject, subject, subject, null, null), entries.map { it.affectedSubject })
        assertEquals(emptyList(), fallback.events)
    }

    @Test
    fun `the profile carries licenses, grants both ways, active punishments and the newest ten tickets of that member only`() {
        val product = fixture.product()
        val tags = fixture.product("tags")
        val expiry = clock.instant().plus(Duration.ofDays(30))
        val own = fixture.license(product, member, expiry)
        fixture.subuser(own.id, subuser)
        fixture.subuser(own.id, other, SubuserStatus.PENDING)
        val theirs = fixture.license(tags, other, null)
        fixture.subuser(theirs.id, member)
        val warn = punish(member, PunishmentType.WARN, tags)
        val suspension = punish(member, PunishmentType.LICENSE_SUSPEND, duration = Duration.ofDays(2))
        val pardoned = punish(member, PunishmentType.MUTE)
        runBlocking { punishments.pardon(staff, reason, pardoned.id) }
        punish(other, PunishmentType.WARN)
        val opened = (1..12).map { clock.advance(Duration.ofMinutes(1)); open(member, product, "https://logs.example/secret").id }
        open(other, product)

        val seen = profile()

        assertEquals(member, seen.userId)
        val held = seen.licenses.single()
        assertEquals(own.id, held.licenseId)
        assertEquals(UserProfile.ProductRef(product, "crates", "Crates"), held.product)
        assertEquals(LicenseSource.MANUAL, held.source)
        assertEquals(expiry, held.expiresAt)
        assertTrue(held.granting)
        assertEquals(setOf(subuser to SubuserStatus.ACTIVE, other to SubuserStatus.PENDING), seen.shared.map { it.memberId to it.status }.toSet())
        val received = seen.received.single()
        assertEquals(other, received.memberId)
        assertEquals(theirs.id, received.licenseId)
        assertEquals(listOf(warn.id, suspension.id), seen.punishments.map { it.id })
        assertEquals(tags, seen.punishments.first().product?.id)
        assertNull(seen.punishments.last().product)
        assertEquals(opened.reversed().take(10), seen.tickets.map { it.id })
        val rendered = seen.toString()
        assertFalse("secret" in rendered, "the ticket log link must not reach the profile")
    }

    @Test
    fun `a lookup is recorded as a staff access with the member as subject, also for an unknown member, and creates no subject`() {
        fixture.license(fixture.product(), member, null)
        val before = subjects()

        val empty = profile(user = 9_999L)

        assertEquals(UserProfile(9_999L, emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), empty)
        assertEquals(before, subjects())
        profile()
        val events = trail.of(StaffAuditAction.USER_LOOKUP)
        assertEquals(listOf(9_999L, member), events.map { it.subjectId })
        assertTrue(events.all { it.actorId == staff.discordUserId && it.roleIds == roles && it.outcome == StaffAuditOutcome.SUCCEEDED })
        assertEquals("/api/v1/admin/users/{userId}", events.first().path)
    }

    @Test
    fun `the punishment history lists ended and active ones newest first, counts older ones, reads nobody else and is recorded`() {
        val tags = fixture.product("tags")
        val first = punish(member, PunishmentType.WARN, tags)
        val pardoned = punish(member, PunishmentType.MUTE)
        runBlocking { punishments.pardon(staff, reason, pardoned.id) }
        val active = punish(member, PunishmentType.LICENSE_SUSPEND, duration = Duration.ofDays(2))
        punish(other, PunishmentType.WARN)
        repeat(50) { punish(member, PunishmentType.WARN) }
        val path = "/api/v1/admin/users/{userId}/punishments"

        val history = runBlocking { lookup().punishments(staff, roles, member, path) }

        assertEquals(50, history.entries.size)
        assertEquals(3L, history.older)
        assertEquals(history.entries.map { it.id }.sortedDescending(), history.entries.map { it.id })
        assertTrue(history.entries.none { it.id in listOf(first.id, pardoned.id, active.id) })
        val small = runBlocking { lookup().punishments(staff, roles, other, path) }
        assertEquals(1, small.entries.size)
        assertEquals(0L, small.older)

        val event = trail.of(StaffAuditAction.PUNISHMENT_LIST).first()
        assertEquals(member, event.subjectId)
        assertEquals(staff.discordUserId, event.actorId)
        assertEquals(path, event.path)
    }

    @Test
    fun `the history carries ended punishments with their product and end, and an unknown member has none`() {
        val tags = fixture.product("tags")
        val warn = punish(member, PunishmentType.WARN, tags)
        val mute = punish(member, PunishmentType.MUTE)
        runBlocking { punishments.pardon(staff, reason, mute.id) }
        val before = subjects()

        val history = runBlocking { lookup().punishments(staff, roles, member, "/p") }
        val unknown = runBlocking { lookup().punishments(staff, roles, 9_999L, "/p") }

        assertEquals(listOf(mute.id, warn.id), history.entries.map { it.id })
        assertNotNull(history.entries.first().endedAt)
        assertNotNull(history.entries.first().endKind)
        assertNull(history.entries.last().endedAt)
        assertEquals(UserProfile.ProductRef(tags, "tags", "Crates"), history.entries.last().product)
        assertNull(history.entries.first().product)
        assertEquals(PunishmentHistory(9_999L, emptyList(), 0L), unknown)
        assertEquals(before, subjects())
    }

    @Test
    fun `a failing trail does not refuse the lookup, a cancelled one does`() {
        fixture.license(fixture.product(), member, null)
        val failing = StaffAuditTrail { throw IllegalStateException("audit down") }

        assertEquals(1, profile(with = failing).licenses.size)

        val cancelling = StaffAuditTrail { throw CancellationException("stopping") }
        var cancelled = false
        try {
            profile(with = cancelling)
        } catch (expected: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun `an expired license is listed but not granting, and grace keeps it granting`() {
        val plain = fixture.product()
        val graceful = fixture.product("tags", grace = 24)
        fixture.license(plain, member, clock.instant().plus(Duration.ofHours(1)))
        fixture.license(graceful, member, clock.instant().plus(Duration.ofHours(1)))

        clock.advance(Duration.ofHours(2))

        val byProduct = profile().licenses.associate { it.product.slug to it.granting }
        assertEquals(mapOf("crates" to false, "tags" to true), byProduct)
    }

    @Test
    fun `the license detail names the holder and the open grants and is recorded, an unknown license is neither`() {
        val product = fixture.product()
        val license = fixture.license(product, member, null)
        fixture.subuser(license.id, subuser)
        fixture.subuser(license.id, other, SubuserStatus.ENDED)
        val path = "/api/v1/admin/licenses/{licenseId}"

        val detail = assertNotNull(runBlocking { lookup().license(staff, roles, license.id, path) })

        assertEquals(member, detail.holderId)
        assertEquals(license.id, detail.license.licenseId)
        assertEquals(listOf(subuser), detail.grants.map { it.memberId })
        val event: StaffAuditEvent = trail.of(StaffAuditAction.LICENSE_VIEW).single()
        assertEquals(member, event.subjectId)
        assertEquals(staff.discordUserId, event.actorId)
        assertEquals(path, event.path)

        assertNull(runBlocking { lookup().license(staff, roles, 99_999L, path) })
        assertEquals(1, trail.events.size)
    }
}
