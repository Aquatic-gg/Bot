package gg.aquatic.bot.staff.audit

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditFormatter
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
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
    ) = StaffAuditEvent.of(Instant.EPOCH, actorId, setOf(5L), action, outcome, "/api/x?code=secret", detail, subjectId)

    @Test
    fun `each staff event lands in the audit log with its actor, action, outcome and the access target`() = runBlocking {
        val cases = listOf(
            event(StaffAuditAction.API_WRITE_DENIED, StaffAuditOutcome.DENIED) to
                Triple(Actor.Staff(STAFF), "api.write_denied", "api.write_denied denied"),
            event(StaffAuditAction.AUDIT_READ, StaffAuditOutcome.SUCCEEDED) to
                Triple(Actor.Staff(STAFF), "staff.audit_read", "staff.audit_read succeeded"),
            event(StaffAuditAction.API_WRITE_REJECTED, StaffAuditOutcome.FAILED, actorId = null, detail = "bad_signature") to
                Triple(Actor.System("api"), "api.write_rejected", "api.write_rejected failed"),
        )

        for ((event, _) in cases) trail.record(event)

        val entries = log.page(access, limit = 10).entries
        assertEquals(cases.map { it.second.first }, entries.map { it.actor })
        assertEquals(cases.map { it.second.second }, entries.map { it.action.value })
        assertEquals(cases.map { it.second.third }, entries.map { it.reason })
        assertTrue(entries.all { it.target == access })
        assertEquals(listOf("DENIED", "SUCCEEDED", "FAILED"), entries.map { it.after?.values?.get("outcome") })
        assertEquals("/api/x", entries.first().after?.values?.get("path"))
        assertEquals("bad_signature", entries.last().after?.values?.get("detail"))
        assertTrue(fallback.events.isEmpty())
    }

    @Test
    fun `the member's own events are found through their user history and an anonymous one is about nobody`() = runBlocking {
        trail.record(event(StaffAuditAction.AUDIT_READ, StaffAuditOutcome.SUCCEEDED))
        trail.record(event(StaffAuditAction.API_READ_REJECTED, StaffAuditOutcome.FAILED, actorId = null))

        val own = log.pageOfUser(STAFF).entries

        assertEquals(listOf("staff.audit_read"), own.map { it.action.value })
        assertEquals(Actor.Staff(STAFF), own.single().actor)
        assertEquals(2, log.page(access).entries.size)
    }

    @Test
    fun `a lookup is recorded about the looked-up member, with no Discord id in the text`() = runBlocking {
        trail.record(event(StaffAuditAction.USER_LOOKUP, StaffAuditOutcome.SUCCEEDED, detail = "found", subjectId = VICTIM))

        val about = log.pageOfUser(VICTIM).entries.single()

        assertEquals(Actor.Staff(STAFF), about.actor)
        assertEquals("found", about.after?.values?.get("detail"))
        assertTrue(about.reason.none(Char::isDigit))
        assertTrue(about.after?.values.orEmpty().values.none { it?.contains(VICTIM.toString()) == true })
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
