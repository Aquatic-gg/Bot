package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.Logger
import kotlin.time.Duration

/**
 * Runs [block] on its own coroutine and waits for it at most [budget]. A blocked database call cannot be interrupted,
 * so only the wait ends at the deadline. Returns null when the budget ran out or the block failed (logged with
 * [failureMessage]); cancellation of the caller is rethrown after the lookup is cancelled.
 */
suspend fun <T : Any> awaitWithin(
    dispatcher: CoroutineDispatcher,
    budget: Duration,
    logger: Logger,
    failureMessage: String,
    block: suspend () -> T,
): T? {
    val lookup = CoroutineScope(dispatcher).async { block() }
    return try {
        withTimeoutOrNull(budget) { lookup.await() }.also { if (it == null) lookup.cancel() }
    } catch (cancellation: CancellationException) {
        lookup.cancel()
        throw cancellation
    } catch (failure: Exception) {
        logger.warn(failureMessage, failure)
        null
    }
}
