package gg.aquatic.bot.panel.audit

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("integration")
class PanelAuditTrailIT {
    private val database = PostgresTestDatabase.startedService()
    private val fallback = RecordingAuditTrail()
    private val trail = DatabasePanelAuditTrail(AuditedTransactions(database), fallback)
    private val log = AuditLog(database)
    private val access = AuditTarget(AuditTargetKind.ACCESS, 0L)

    private fun event(
        action: PanelAuditAction,
        outcome: PanelAuditOutcome,
        actorId: Long? = STAFF,
        detail: String = "",
        subjectId: Long? = null,
    ) = PanelAuditEvent.of(Instant.EPOCH, actorId, setOf(5L), action, outcome, "/panel/x?code=secret", detail, subjectId)

    @Test
    fun `each panel event lands in the audit log with its actor, action, outcome and the access target`() = runBlocking {
        val cases = listOf(
            event(PanelAuditAction.LOGIN, PanelAuditOutcome.SUCCEEDED) to Triple(Actor.Staff(STAFF), "panel.login", "panel.login succeeded"),
            event(PanelAuditAction.LOGOUT, PanelAuditOutcome.SUCCEEDED) to Triple(Actor.Staff(STAFF), "panel.logout", "panel.logout succeeded"),
            event(PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED) to
                Triple(Actor.Staff(STAFF), "panel.login_denied", "panel.login_denied denied"),
            event(PanelAuditAction.LOGIN, PanelAuditOutcome.FAILED, actorId = null, detail = "discord_unavailable") to
                Triple(Actor.System("panel"), "panel.login", "panel.login failed"),
        )

        for ((event, _) in cases) trail.record(event)

        val entries = log.page(access, limit = 10).entries
        assertEquals(cases.map { it.second.first }, entries.map { it.actor })
        assertEquals(cases.map { it.second.second }, entries.map { it.action.value })
        assertEquals(cases.map { it.second.third }, entries.map { it.reason })
        assertTrue(entries.all { it.target == access })
        assertEquals(listOf("SUCCEEDED", "SUCCEEDED", "DENIED", "FAILED"), entries.map { it.after?.values?.get("outcome") })
        assertEquals("/panel/x", entries.first().after?.values?.get("path"))
        assertEquals("discord_unavailable", entries.last().after?.values?.get("detail"))
        assertTrue(fallback.events.isEmpty())
    }

    @Test
    fun `the member's own events are found through their user history and an anonymous one is about nobody`() = runBlocking {
        trail.record(event(PanelAuditAction.LOGIN, PanelAuditOutcome.SUCCEEDED))
        trail.record(event(PanelAuditAction.LOGIN, PanelAuditOutcome.FAILED, actorId = null))

        val own = log.pageOfUser(STAFF).entries

        assertEquals(listOf("panel.login"), own.map { it.action.value })
        assertEquals(Actor.Staff(STAFF), own.single().actor)
        assertEquals(2, log.page(access).entries.size)
    }

    @Test
    fun `a revoked session is recorded about the revoked member, with no Discord id in the text`() = runBlocking {
        trail.record(event(PanelAuditAction.SESSION_REVOKED, PanelAuditOutcome.SUCCEEDED, detail = "session_revoked", subjectId = VICTIM))

        val about = log.pageOfUser(VICTIM).entries.single()

        assertEquals(Actor.Staff(STAFF), about.actor)
        assertEquals("session_revoked", about.after?.values?.get("detail"))
        assertTrue(about.reason.none(Char::isDigit))
        assertTrue(about.after?.values.orEmpty().values.none { it?.contains(VICTIM.toString()) == true })
    }

    private companion object {
        const val STAFF = 111L
        const val VICTIM = 424_242L
    }
}
