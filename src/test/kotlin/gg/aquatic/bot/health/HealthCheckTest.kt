package gg.aquatic.bot.health

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HealthCheckTest {
    @Test
    fun `ready is false and names the failing probe`() = runTest {
        val check = HealthCheck(
            mapOf(
                "gateway" to HealthProbe { true },
                "database" to HealthProbe { false },
            ),
        )

        val report = check.report()

        assertEquals(listOf("database"), report.failing)
        assertEquals(false, report.ready)
    }

    @Test
    fun `a probe that throws counts as failed`() = runTest {
        val check = HealthCheck(mapOf("database" to HealthProbe { error("connection refused") }))

        assertEquals(listOf("database"), check.report().failing)
    }

    @Test
    fun `a probe exceeding its timeout counts as failed`() = runTest {
        val check = HealthCheck(
            mapOf(
                "database" to HealthProbe { awaitCancellation() },
                "gateway" to HealthProbe { true },
            ),
            timeout = 1500.milliseconds,
        )

        val report = check.report()

        assertEquals(listOf("database"), report.failing)
        assertEquals(1500L, testScheduler.currentTime)
    }

    @Test
    fun `probes run in parallel so the answer takes one timeout, not the sum`() = runTest {
        val check = HealthCheck(
            mapOf(
                "a" to HealthProbe { awaitCancellation() },
                "b" to HealthProbe { awaitCancellation() },
                "c" to HealthProbe { awaitCancellation() },
            ),
            timeout = 1.seconds,
        )

        val report = check.report()

        assertEquals(3, report.failing.size)
        assertEquals(1000L, testScheduler.currentTime)
    }
}
