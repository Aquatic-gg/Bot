package gg.aquatic.bot.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LifecycleTest {
    private val events = mutableListOf<String>()

    private inner class FakeService(
        override val name: String,
        override val stopTimeout: Duration = 2.seconds,
        private val onStart: suspend () -> Unit = {},
        private val onStop: suspend () -> Unit = {},
    ) : Service {
        override suspend fun start() {
            onStart()
            events += "start $name"
        }

        override suspend fun stop() {
            onStop()
            events += "stop $name"
        }
    }

    @Test
    fun `stop runs services in reverse start order`() = runTest {
        val lifecycle = Lifecycle(listOf(FakeService("database"), FakeService("http"), FakeService("discord")))

        lifecycle.start()
        events.clear()
        lifecycle.stop()

        assertEquals(listOf("stop discord", "stop http", "stop database"), events)
    }

    @Test
    fun `failed start stops the services already started`() = runTest {
        val broken = FakeService("discord", onStart = { error("login rejected") })
        val lifecycle = Lifecycle(listOf(FakeService("database"), FakeService("http"), broken))

        val failure = assertFailsWith<IllegalStateException> { lifecycle.start() }

        assertEquals("login rejected", failure.message)
        assertEquals(listOf("start database", "start http", "stop http", "stop database"), events)
    }

    @Test
    fun `cancelling a start in progress still stops the services already started`() = runTest {
        val suspended = FakeService("discord", onStart = { awaitCancellation() })
        val lifecycle = Lifecycle(listOf(FakeService("database"), FakeService("http"), suspended))
        val starting = launch { lifecycle.start() }
        advanceUntilIdle()
        assertEquals(listOf("start database", "start http"), events)

        starting.cancelAndJoin()

        assertEquals(listOf("start database", "start http", "stop http", "stop database"), events)
    }

    @Test
    fun `stop continues after a service fails to stop`() = runTest {
        val failing = FakeService("discord", onStop = { error("gateway exploded") })
        val lifecycle = Lifecycle(listOf(FakeService("database"), failing))

        lifecycle.start()
        events.clear()
        lifecycle.stop()

        assertEquals(listOf("stop database"), events)
    }

    @Test
    fun `stop moves on when a service exceeds its timeout`() = runTest {
        val hanging = FakeService("discord", stopTimeout = 4.seconds, onStop = { awaitCancellation() })
        val lifecycle = Lifecycle(listOf(FakeService("database"), hanging))

        lifecycle.start()
        events.clear()
        lifecycle.stop()

        assertEquals(listOf("stop database"), events)
        assertEquals(4.seconds.inWholeMilliseconds, testScheduler.currentTime)
    }

    @Test
    fun `all stops together fit the stop budget even when every service hangs`() = runTest {
        val services = (1..6).map { FakeService("s$it", stopTimeout = 4.seconds, onStop = { awaitCancellation() }) }
        val lifecycle = Lifecycle(services, stopBudget = 9.seconds, timeSource = testTimeSource)

        lifecycle.start()
        lifecycle.stop()

        assertEquals(9.seconds.inWholeMilliseconds, testScheduler.currentTime)
    }

    @Test
    fun `a second stop does not stop anything again`() = runTest {
        val lifecycle = Lifecycle(listOf(FakeService("database")))

        lifecycle.start()
        lifecycle.stop()
        events.clear()
        lifecycle.stop()

        assertEquals(emptyList(), events)
    }
}
