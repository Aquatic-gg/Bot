package gg.aquatic.bot.testkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/** Pause a fake remote call at a known point, with a bound if the caller never reaches it. */
class OperationBarrier {
    private val entered = CompletableDeferred<Unit>()
    private val resume = CompletableDeferred<Unit>()

    suspend fun pause() {
        entered.complete(Unit)
        withTimeout(15.seconds) { resume.await() }
    }

    suspend fun awaitEntry() {
        withTimeout(15.seconds) { entered.await() }
    }

    fun release() {
        resume.complete(Unit)
    }
}
