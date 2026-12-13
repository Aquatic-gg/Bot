package gg.aquatic.bot.reconcile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReconcileQueueTest {
    // backgroundScope work is ignored by advanceUntilIdle, so the worker gets a scope of its own on the test scheduler
    private fun TestScope.workerScope(): CoroutineScope {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]?.invokeOnCompletion { scope.cancel() }
        return scope
    }

    @Test
    fun `a user enqueued twice while pending is processed once, in arrival order`() = runTest {
        val seen = mutableListOf<Long>()
        val queue = ReconcileQueue(workerScope()) { seen += it }
        queue.start()
        queue.enqueue(1)
        queue.enqueue(2)
        queue.enqueue(1)
        assertEquals(2, queue.size())
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), seen)
        assertEquals(0, queue.size())
    }

    @Test
    fun `a user enqueued while being processed is processed again`() = runTest {
        val seen = mutableListOf<Long>()
        lateinit var queue: ReconcileQueue
        queue = ReconcileQueue(workerScope()) {
            seen += it
            if (seen.size == 1) queue.enqueue(it)
        }
        queue.start()
        queue.enqueue(1)
        advanceUntilIdle()
        assertEquals(listOf(1L, 1L), seen)
    }

    @Test
    fun `a failing user does not stop the worker`() = runTest {
        val seen = mutableListOf<Long>()
        val queue = ReconcileQueue(workerScope()) {
            if (it == 1L) error("boom")
            seen += it
        }
        queue.start()
        queue.enqueue(1)
        queue.enqueue(2)
        advanceUntilIdle()
        queue.enqueue(3)
        advanceUntilIdle()
        assertEquals(listOf(2L, 3L), seen)
    }

    @Test
    fun `a full queue refuses new users but still accepts a pending one`() = runTest {
        val seen = mutableListOf<Long>()
        val queue = ReconcileQueue(workerScope(), capacity = 2) { seen += it }
        queue.start()
        assertTrue(queue.enqueue(1))
        assertTrue(queue.enqueue(2))
        assertFalse(queue.enqueue(3))
        assertTrue(queue.enqueue(2))
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), seen)
    }

    @Test
    fun `users enqueued before the start are processed once it starts, none before`() = runTest {
        val seen = mutableListOf<Long>()
        val queue = ReconcileQueue(workerScope()) { seen += it }
        queue.enqueue(1)
        advanceUntilIdle()
        assertEquals(emptyList(), seen)

        queue.start()
        advanceUntilIdle()

        assertEquals(listOf(1L), seen)
    }

    @Test
    fun `stop returns only after the item in flight has unwound, and nothing is processed after it`() = runTest {
        val events = mutableListOf<String>()
        val queue = ReconcileQueue(workerScope()) {
            events += "start $it"
            try {
                awaitCancellation()
            } finally {
                events += "end $it"
            }
        }
        queue.start()
        queue.enqueue(1)
        queue.enqueue(2)
        advanceUntilIdle()

        queue.stop()
        events += "stopped"
        queue.enqueue(3)
        advanceUntilIdle()

        assertEquals(listOf("start 1", "end 1", "stopped"), events)
    }
}
