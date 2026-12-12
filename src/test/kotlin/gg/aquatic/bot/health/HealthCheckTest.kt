package gg.aquatic.bot.health

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HealthCheckTest {
    private fun TestScope.healthCheck(probes: Map<String, HealthProbe>, timeout: Duration = 1500.milliseconds) =
        HealthCheck(probes, timeout, StandardTestDispatcher(testScheduler))

    @Test
    fun `ready is false and names the failing probe`() = runTest {
        val check = healthCheck(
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
        val check = healthCheck(mapOf("database" to HealthProbe { error("connection refused") }))

        assertEquals(listOf("database"), check.report().failing)
    }

    @Test
    fun `a probe exceeding its timeout counts as failed`() = runTest {
        val check = healthCheck(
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
        val check = healthCheck(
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

    @Test
    fun `a probe that blocks its thread releases the caller at the timeout`() = runBlocking {
        val release = CountDownLatch(1)
        val check = HealthCheck(
            mapOf("database" to HealthProbe { release.await(10, TimeUnit.SECONDS) }),
            timeout = 200.milliseconds,
        )
        val started = TimeSource.Monotonic.markNow()

        val report = try {
            check.report()
        } finally {
            release.countDown()
        }

        assertEquals(listOf("database"), report.failing)
        assertTrue(started.elapsedNow() < 3.seconds, "report waited ${started.elapsedNow()} for a blocked probe")
    }
}
