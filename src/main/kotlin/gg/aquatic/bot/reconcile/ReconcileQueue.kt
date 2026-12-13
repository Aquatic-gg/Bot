package gg.aquatic.bot.reconcile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
    private val scope: CoroutineScope,
    private val capacity: Int = 10_000,
    private val process: suspend (Long) -> Unit,
) {
    private val logger = LoggerFactory.getLogger(ReconcileQueue::class.java)
    private val lock = Mutex()
    private val pending = LinkedHashSet<Long>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null

    /** Starts the worker; users enqueued before it are handled as soon as it runs. Calling it again does nothing. */
    @Synchronized
    fun start() {
        if (worker == null) worker = scope.launch { work() }
    }

    /** Returns false when the queue is full and [userId] was not accepted. */
    suspend fun enqueue(userId: Long): Boolean {
        val accepted = lock.withLock {
            pending.contains(userId) || (pending.size < capacity && pending.add(userId))
        }
        if (accepted) signal.trySend(Unit) else logger.warn("Reconcile queue full, user {} left for the next full pass", userId)
        return accepted
    }

    suspend fun size(): Int = lock.withLock { pending.size }

    /** Cancels the worker and returns once it has finished, so no user is processed after this returns. */
    suspend fun stop() {
        signal.close()
        val running = synchronized(this) { worker }
        running?.cancelAndJoin()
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
