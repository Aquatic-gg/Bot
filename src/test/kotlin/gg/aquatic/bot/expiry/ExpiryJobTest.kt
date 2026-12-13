package gg.aquatic.bot.expiry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class ExpiryJobTest {
    private class Sweep(override val name: String, private val body: suspend () -> Unit = {}) : ExpirySweep {
        var runs = 0
            private set

        override suspend fun run() {
            runs++
            body()
        }
    }

    @Test
    fun `it is the 30 second access-expiry job`() {
        val job = ExpiryJob(emptyList())

        assertEquals("access-expiry", job.name)
        assertEquals(30.seconds, job.interval)
        assertEquals(30.seconds, job.initialDelay)
    }

    @Test
    fun `a failing sweep does not keep the next one from running`() = runTest {
        val broken = Sweep("broken") { error("database down") }
        val healthy = Sweep("healthy")

        ExpiryJob(listOf(broken, healthy)).run()

        assertEquals(1, broken.runs)
        assertEquals(1, healthy.runs)
    }

    @Test
    fun `cancellation is not swallowed and stops the later sweeps`() = runTest {
        val cancelled = Sweep("cancelled") { throw CancellationException("stop") }
        val later = Sweep("later")

        assertFailsWith<CancellationException> { ExpiryJob(listOf(cancelled, later)).run() }

        assertEquals(0, later.runs)
    }
}
