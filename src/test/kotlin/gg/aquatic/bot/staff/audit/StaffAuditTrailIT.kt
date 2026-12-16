package gg.aquatic.bot.staff.audit

import gg.aquatic.bot.audit.AccessSubjects
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditFilter
import gg.aquatic.bot.audit.AuditFormatter
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class StaffAuditTrailIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val fallback = RecordingAuditTrail()
    private val trail = DatabaseStaffAuditTrail(audited, fallback)
    private val log = AuditLog(database)
    private val access = AuditTarget(AuditTargetKind.ACCESS, 0L)

    private fun event(
        action: StaffAuditAction,
        outcome: StaffAuditOutcome,
        actorId: Long? = STAFF,
        detail: String = "",
        subjectId: Long? = null,
        subjects: AccessSubjects? = null,
    ) = StaffAuditEvent.of(Instant.EPOCH, actorId, setOf(5L), action, outcome, "/api/x?code=secret", detail, subjectId, subjects)

    @Test
    fun `each staff event lands in the audit log with its actor, action, outcome and the access target`() = runBlocking {
        val cases = listOf(
            event(StaffAuditAction.API_WRITE_DENIED, StaffAuditOutcome.DENIED) to
                Triple(Actor.Staff(STAFF), "api.write_denied", "api.write_denied denied"),
            event(StaffAuditAction.AUDIT_READ, StaffAuditOutcome.SUCCEEDED) to
                Triple(Actor.Staff(STAFF), "staff.audit_read", "staff.audit_read succeeded"),
            event(StaffAuditAction.API_WRITE_REJECTED, StaffAuditOutcome.DENIED, actorId = null, detail = "bad_signature") to
                Triple(Actor.System("api"), "api.write_rejected", "api.write_rejected denied"),
        )

        for ((event, _) in cases) trail.record(event)

        val entries = log.page(access, limit = 10).entries
        assertEquals(cases.map { it.second.first }, entries.map { it.actor })
        assertEquals(cases.map { it.second.second }, entries.map { it.action.value })
        assertEquals(cases.map { it.second.third }, entries.map { it.reason })
        assertTrue(entries.all { it.target == access })
        assertEquals(listOf("DENIED", "SUCCEEDED", "DENIED"), entries.map { it.after?.values?.get("outcome") })
        assertEquals("/api/x", entries.first().after?.values?.get("path"))
        assertEquals("bad_signature", entries.last().after?.values?.get("detail"))
        assertTrue(fallback.events.isEmpty())
    }

    @Test
    fun `the member's own events are found through their user history and an anonymous one is about nobody`() = runBlocking {
        trail.record(event(StaffAuditAction.AUDIT_READ, StaffAuditOutcome.SUCCEEDED))
        trail.record(event(StaffAuditAction.API_READ_REJECTED, StaffAuditOutcome.DENIED, actorId = null))

        val own = log.pageOfUser(STAFF).entries

        assertEquals(listOf("staff.audit_read"), own.map { it.action.value })
        assertEquals(Actor.Staff(STAFF), own.single().actor)
        assertEquals(2, log.page(access).entries.size)
    }

    @Test
    fun `a lookup is recorded about the looked-up member, with no Discord id in the text`() = runBlocking {
        val subjects = database.transaction {
            Subjects.idOf(this, VICTIM)
            AccessSubjects.read(this, STAFF, VICTIM)
        }
        trail.record(event(StaffAuditAction.USER_LOOKUP, StaffAuditOutcome.SUCCEEDED, detail = "found", subjectId = VICTIM, subjects = subjects))

        val about = log.pageOfUser(VICTIM).entries.single()

        assertEquals(Actor.Staff(STAFF), about.actor)
        assertEquals("found", about.after?.values?.get("detail"))
        assertTrue(about.reason.none(Char::isDigit))
        assertTrue(about.after?.values.orEmpty().values.none { it?.contains(VICTIM.toString()) == true })
    }

    @Test
    fun `a delayed audit search records the old pseudonym and a new search cannot restore it`() = runBlocking {
        val clock = MutableClock()
        val pending = RecordingAuditTrail()
        val privacy = ErasureService(database, clock)
        val subject = database.transaction { Subjects.idOf(this, VICTIM) }
        val filter = AuditFilter(userId = VICTIM)
        AuditQuery(log, pending, clock).search(Actor.Staff(STAFF), emptySet(), filter, 10, null, "/audit")
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(VICTIM), STAFF, reviewed = true))
        trail.record(pending.events.single())
        AuditQuery(log, trail, clock).search(Actor.Staff(STAFF), emptySet(), filter, 10, null, "/audit")

        assertNull(database.transaction { Subjects.existing(this, VICTIM) })
        val reads = log.history(access)
        assertEquals(listOf(subject, null), reads.map { it.affectedSubject })
        assertEquals(listOf(Actor.Staff(STAFF), Actor.Staff(STAFF)), reads.map { it.actor })
        assertEquals(emptyList(), fallback.events)
    }

    @Test
    fun `a delayed denial without a read snapshot cannot restore a staff identity`() = runBlocking {
        val clock = MutableClock()
        val privacy = ErasureService(database, clock)
        val delayed = event(StaffAuditAction.API_READ_DENIED, StaffAuditOutcome.DENIED)
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(STAFF), VICTIM, reviewed = true))
        trail.record(delayed)
        assertNull(database.transaction { Subjects.existing(this, STAFF) })
        assertNull(log.history(access).single().actor)
        assertEquals(emptyList(), fallback.events)
    }

    @Test
    fun `a first-time staff actor erased after a search stays anonymous on the delayed entry`() = runBlocking {
        val clock = MutableClock()
        val pending = RecordingAuditTrail()
        val privacy = ErasureService(database, clock)
        assertNull(database.transaction { Subjects.existing(this, STAFF) })
        AuditQuery(log, pending, clock).search(Actor.Staff(STAFF), emptySet(), AuditFilter(productId = 51), 10, null, "/audit")
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(STAFF), VICTIM, reviewed = true))
        trail.record(pending.events.single())

        assertNull(database.transaction { Subjects.existing(this, STAFF) })
        assertNull(log.history(access).single().actor)
        assertEquals(emptyList(), fallback.events)
    }

    @Test
    fun `rows the removed panel wrote stay readable through the audit query`() = runBlocking {
        legacyRow(Actor.Staff(STAFF), "panel.login", "succeeded", affected = STAFF)
        legacyRow(Actor.System("panel"), "panel.login_denied", "denied", affected = null)

        val text = AuditFormatter.format(log.page(access, limit = 10))

        assertContains(text, "panel.login:")
        assertContains(text, "panel.login_denied:")
        assertContains(text, "<@$STAFF> panel.login:")
        assertContains(text, " panel panel.login_denied:")
        assertEquals(listOf("panel.login"), log.pageOfUser(STAFF).entries.map { it.action.value })
    }

    private suspend fun legacyRow(actor: Actor, action: String, outcome: String, affected: Long?) {
        val reason = checkNotNull(Reason.parse("$action $outcome"))
        val after = Snapshot(mapOf("outcome" to outcome.uppercase(), "path" to "/panel/auth/callback", "detail" to ""))
        audited.write(actor, reason) { scope ->
            scope.record(AuditAction(action), access, after = after, affected = affected)
        }
    }

    private companion object {
        const val STAFF = 111L
        const val VICTIM = 424_242L
    }
}
