package gg.aquatic.bot.panel.audit

import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DatabasePanelAuditTrailTest {
    private val fallback = RecordingAuditTrail()
    private val event = PanelAuditEvent.of(
        Instant.EPOCH, 111L, emptySet(), PanelAuditAction.LOGIN, PanelAuditOutcome.SUCCEEDED, "/panel/auth/callback",
    )

    private fun TestScope.trail(persist: suspend (PanelAuditEvent) -> Unit) =
        DatabasePanelAuditTrail(persist, fallback, 2.seconds, StandardTestDispatcher(testScheduler))

    @Test
    fun `a write that never finishes releases the caller after the wait and the event is logged instead`() = runTest {
        val trail = trail { awaitCancellation() }

        trail.record(event)

        assertEquals(2_000, currentTime)
        assertEquals(listOf(event), fallback.events)
        trail.stop()
    }

    @Test
    fun `a failing write is logged once and the exception does not reach the caller`() = runTest {
        val trail = trail { error("database down") }

        trail.record(event)

        assertEquals(listOf(event), fallback.events)
        trail.stop()
    }

    @Test
    fun `a write that succeeds is not logged a second time`() = runTest {
        val written = mutableListOf<PanelAuditEvent>()
        val trail = trail { written += it }

        trail.record(event)

        assertEquals(listOf(event), written)
        assertTrue(fallback.events.isEmpty())
        trail.stop()
    }
}
