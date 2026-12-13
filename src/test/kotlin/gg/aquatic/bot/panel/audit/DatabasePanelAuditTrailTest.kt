package gg.aquatic.bot.panel.audit

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.slf4j.LoggerFactory
import java.time.Duration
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
    fun `events without a staff member are written 20 a minute and the rest only counted and logged`() = runTest {
        val logger = LoggerFactory.getLogger(DatabasePanelAuditTrail::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        val clock = MutableClock()
        val written = mutableListOf<PanelAuditEvent>()
        val trail = DatabasePanelAuditTrail({ written += it }, fallback, 2.seconds, StandardTestDispatcher(testScheduler), clock)
        val stranger = PanelAuditEvent.of(
            Instant.EPOCH, null, emptySet(), PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED, "/panel/auth/callback", "oauth_failed",
        )
        try {
            repeat(50) { trail.record(stranger) }
            trail.record(event)
            assertEquals(21, written.size)
            assertTrue(fallback.events.isEmpty())

            clock.advance(Duration.ofSeconds(61))
            trail.run()
            trail.record(stranger)

            assertEquals(22, written.size)
            val counts = appender.list.filter { "were not audited" in it.formattedMessage }.map { it.formattedMessage }
            assertEquals(listOf("30 panel events anybody can cause were not audited in the last minute"), counts)
        } finally {
            logger.detachAppender(appender)
            trail.stop()
        }
    }

    @Test
    fun `refused logins of a signed-in non-staff user are capped like anonymous ones while staff events are not`() = runTest {
        val logger = LoggerFactory.getLogger(DatabasePanelAuditTrail::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        val written = mutableListOf<PanelAuditEvent>()
        val trail = DatabasePanelAuditTrail({ written += it }, fallback, 2.seconds, StandardTestDispatcher(testScheduler), MutableClock())
        val denied = PanelAuditEvent.of(
            Instant.EPOCH, 222L, emptySet(), PanelAuditAction.LOGIN_DENIED, PanelAuditOutcome.DENIED, "/panel/auth/callback", "not_member",
        )
        try {
            repeat(21) { trail.record(denied) }
            trail.record(event)

            assertEquals(21, written.size)
            assertEquals(1, written.count { it.action == PanelAuditAction.LOGIN })
            assertEquals(20, written.count { it.action == PanelAuditAction.LOGIN_DENIED })
            assertTrue(appender.list.any { "More than 20 panel events anybody can cause in a minute" in it.formattedMessage })
        } finally {
            logger.detachAppender(appender)
            trail.stop()
        }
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
