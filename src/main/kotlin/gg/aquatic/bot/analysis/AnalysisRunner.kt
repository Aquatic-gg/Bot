package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.source.TextSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads the texts of a message off the listener and answers in its thread. At most [PARALLELISM] analyses run at once and at
 * most [MAX_PENDING] wait for their turn; a submit beyond that is dropped, so a flood of messages costs a counter and nothing else.
 * The work runs on [dispatcher], which must be small because analyzers use the processor. [stop] cancels everything in flight
 * and nothing is posted after it. Failures are logged by thread and exception class, never with the text, and never rethrown.
 */
class AnalysisRunner(
    private val fetch: suspend (TextSource) -> AnalysisInput?,
    private val analyzers: List<Analyzer>,
    private val post: suspend (threadId: Long, text: String) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(PARALLELISM),
) {
    private val logger = LoggerFactory.getLogger(AnalysisRunner::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val permits = Semaphore(PARALLELISM)
    private val pending = AtomicInteger()

    /** Analyzes [sources] and posts the answer in [threadId]; returns at once, and does nothing when stopped or too busy. */
    fun submit(threadId: Long, sources: List<TextSource>) {
        if (sources.isEmpty() || !scope.isActive) return
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet()
            logger.debug("Dropped the analysis for thread {}: {} are already waiting", threadId, MAX_PENDING)
            return
        }
        scope.launch {
            try {
                permits.withPermit { process(threadId, sources) }
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    /** Cancels every analysis, running or waiting; nothing is posted afterwards. */
    fun stop() {
        scope.cancel()
    }

    private suspend fun process(threadId: Long, sources: List<TextSource>) {
        try {
            val results = ArrayList<AnalysisResult>()
            val notes = LinkedHashSet<String>()
            for (source in sources.take(AnalysisLimits.MAX_SOURCES)) {
                val input = fetch(source)
                if (input == null) {
                    if (source !is TextSource.Pasted) notes += "could not read ${source.label}"
                    continue
                }
                if (input.truncated) notes += "only the first 2 MB were read"
                for (analyzer in analyzers.filter { it.accepts(source) }) {
                    val result = analyzer.analyze(input, Deadline.ofMillis())
                    if (result.partial) notes += "analysis stopped after 2 s"
                    results += result
                }
            }
            val text = AnalysisReply.text(results, notes.toList(), explicit = sources.any { it !is TextSource.Pasted }) ?: return
            currentCoroutineContext().ensureActive()
            post(threadId, text)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("The log analysis for thread {} failed ({})", threadId, failure.javaClass.simpleName)
        }
    }

    companion object {
        const val PARALLELISM = 2
        const val MAX_PENDING = 16
    }
}
