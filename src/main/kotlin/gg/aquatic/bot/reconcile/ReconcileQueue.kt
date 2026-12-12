package gg.aquatic.bot.reconcile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory

/**
 * Users waiting to be reconciled, each at most once, handled one at a time by a single worker so no member is
 * ever reconciled by two triggers at once. A user enqueued while being handled is handled again afterwards.
 * When [capacity] users are pending, further users are refused; the periodic full pass picks them up.
 */
class ReconcileQueue(
    scope: CoroutineScope,
    private val capacity: Int = 10_000,
    private val process: suspend (Long) -> Unit,
) {
    private val logger = LoggerFactory.getLogger(ReconcileQueue::class.java)
    private val lock = Mutex()
    private val pending = LinkedHashSet<Long>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val worker: Job = scope.launch { work() }

    /** Returns false when the queue is full and [userId] was not accepted. */
    suspend fun enqueue(userId: Long): Boolean {
        val accepted = lock.withLock {
            pending.contains(userId) || (pending.size < capacity && pending.add(userId))
        }
        if (accepted) signal.trySend(Unit) else logger.warn("Reconcile queue full, user {} left for the next full pass", userId)
        return accepted
    }

    suspend fun size(): Int = lock.withLock { pending.size }

    fun stop() {
        signal.close()
        worker.cancel()
    }

    private suspend fun work() {
        for (ignored in signal) {
            while (true) {
                val userId = next() ?: break
                try {
                    process(userId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logger.error("Reconciling user {} failed", userId, failure)
                }
            }
        }
    }

    private suspend fun next(): Long? = lock.withLock {
        val first = pending.firstOrNull() ?: return@withLock null
        pending.remove(first)
        first
    }
}
