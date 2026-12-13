package gg.aquatic.bot.api.write

import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.test.runTest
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
}
