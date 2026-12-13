package gg.aquatic.bot.api.write

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.test.runTest
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class RejectionAuditTest {
    private val clock = MutableClock()
    private val trail = RecordingAuditTrail()
    private val audit = RejectionAudit(trail, clock)

    @Test
    fun `a flood of refused calls writes 20 entries a minute and the next minute starts afresh`() = runTest {
        repeat(50) { audit.rejected("/api/v1/admin/products", "bad_signature") }
        assertEquals(20, trail.events.size)

        clock.advance(Duration.ofSeconds(61))
        repeat(3) { audit.denied("/api/v1/admin/products", 7L, "missing_permission") }

        assertEquals(23, trail.events.size)
    }

    @Test
    fun `refused reads and writes share one burst limit`() = runTest {
        repeat(15) { audit.rejected("/api/v1/admin/products", "bad_signature") }
        repeat(15) { audit.readRejected("/api/v1/admin/permissions", "bad_signature") }

        assertEquals(20, trail.events.size)
        assertEquals(5, trail.of(StaffAuditAction.API_READ_REJECTED).size)
    }

    @Test
    fun `a burst followed by silence has its dropped count logged when the window closes`() = runTest {
        val logger = LoggerFactory.getLogger(RejectionAudit::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        try {
            repeat(50) { audit.rejected("/api/v1/admin/products", "bad_signature") }
            audit.run()
            assertEquals(emptyList(), appender.list.filter { "were not audited" in it.formattedMessage })

            clock.advance(Duration.ofSeconds(60))
            audit.run()
            audit.run()

            val counts = appender.list.filter { "were not audited" in it.formattedMessage }
            assertEquals(listOf("30 refused write calls were not audited in the last minute"), counts.map { it.formattedMessage })
        } finally {
            logger.detachAppender(appender)
        }
    }
}
