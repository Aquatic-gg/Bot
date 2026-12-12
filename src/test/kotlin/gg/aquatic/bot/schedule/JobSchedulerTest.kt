package gg.aquatic.bot.schedule

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class JobSchedulerTest {
    private class CountingJob(
        override val name: String,
        override val interval: Duration = 10.seconds,
        override val initialDelay: Duration = Duration.ZERO,
        private val body: suspend (run: Int) -> Unit = {},
    ) : ScheduledJob {
        var runs = 0
            private set

        override suspend fun run() {
            runs++
            body(runs)
        }
    }

    private fun TestScope.scheduler(vararg jobs: ScheduledJob) =
        JobScheduler(jobs.toList(), StandardTestDispatcher(testScheduler))

    @Test
    fun `a failing run does not stop later runs`() = runTest {
        val flaky = CountingJob("expiry") { run -> if (run == 1) error("database down") }
        val scheduler = scheduler(flaky)

        scheduler.start()
        advanceTimeBy(25.seconds)
        runCurrent()
        scheduler.stop()

        assertEquals(3, flaky.runs)
    }

    @Test
    fun `a failing job does not stop another job`() = runTest {
        val broken = CountingJob("broken") { error("always") }
        val healthy = CountingJob("healthy")
        val scheduler = scheduler(broken, healthy)

        scheduler.start()
        advanceTimeBy(25.seconds)
        runCurrent()
        scheduler.stop()

        assertEquals(3, healthy.runs)
    }

    @Test
    fun `the interval counts from the end of a run so runs never overlap`() = runTest {
        val slow = CountingJob("slow", interval = 10.seconds) { delay(30.seconds) }
        val scheduler = scheduler(slow)

        scheduler.start()
        advanceTimeBy(70.seconds)
        runCurrent()
        scheduler.stop()

        assertEquals(2, slow.runs)
    }

    @Test
    fun `stop cancels a run in flight and later runs never start`() = runTest {
        val slow = CountingJob("slow") { delay(60.seconds) }
        val scheduler = scheduler(slow)

        scheduler.start()
        advanceTimeBy(5.seconds)
        scheduler.stop()
        advanceTimeBy(300.seconds)

        assertEquals(1, slow.runs)
    }

    @Test
    fun `a job without a positive interval is rejected at construction`() = runTest {
        assertFailsWith<IllegalArgumentException> {
            JobScheduler(listOf(CountingJob("spin", interval = Duration.ZERO)))
        }
    }
}
