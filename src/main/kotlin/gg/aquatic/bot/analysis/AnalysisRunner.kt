package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.support.SupportHints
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads the texts of a message off the listener and answers in its thread. At most [PARALLELISM] analyses run at once and
 * at most [MAX_PENDING] are running or waiting for their turn, [MAX_PENDING_PER_THREAD] of them for one thread, so one ticket
 * cannot take every place; a submit beyond that is dropped, so a flood of messages costs a counter and nothing else.
 * The work runs on [dispatcher], which must be small because analyzers use the processor. [stop] cancels everything in flight
 * and nothing is posted after it. Failures are logged by thread and exception class, never with the text, and never rethrown.
 */
class AnalysisRunner(
    private val fetch: suspend (TextSource) -> AnalysisInput?,
    private val analyzers: List<Analyzer>,
    private val post: suspend (threadId: Long, text: String) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(PARALLELISM),
    private val validate: suspend (Long, AnalysisInput) -> String = { _, _ -> "Validation is unavailable." },
    private val hints: SupportHints? = null,
) {
    private val logger = LoggerFactory.getLogger(AnalysisRunner::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val permits = Semaphore(PARALLELISM)
    private val pending = AtomicInteger()
    private val pendingByThread = ConcurrentHashMap<Long, Int>()

    /** Analyzes [sources] and posts the answer in [threadId]; returns at once, and does nothing when stopped or too busy. */
    fun submit(threadId: Long, sources: List<TextSource>, advice: String? = null) {
        if ((sources.isEmpty() && advice == null) || !scope.isActive) return
        var admitted = false
        pendingByThread.compute(threadId) { _, count ->
            val current = count ?: 0
            admitted = current < MAX_PENDING_PER_THREAD
            if (admitted) current + 1 else current
        }
        if (!admitted) {
            logger.debug("Dropped the analysis for thread {}: {} of its own are already running or waiting", threadId, MAX_PENDING_PER_THREAD)
            return
        }
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet()
            release(threadId)
            logger.debug("Dropped the analysis for thread {}: {} are already running or waiting", threadId, MAX_PENDING)
            return
        }
        scope.launch {
            try {
                permits.withPermit { process(threadId, sources, advice) }
            } finally {
                pending.decrementAndGet()
                release(threadId)
            }
        }
    }

    private fun release(threadId: Long) {
        pendingByThread.compute(threadId) { _, count -> if (count == null || count <= 1) null else count - 1 }
    }

    /** Cancels every analysis, running or waiting; nothing is posted afterwards. */
    fun stop() {
        scope.cancel()
    }

    private suspend fun process(threadId: Long, sources: List<TextSource>, advice: String?) {
        try {
            val results = ArrayList<AnalysisResult>()
            val notes = LinkedHashSet<String>()
            val configs = mutableListOf<String>()
            var explicitLog = false
            for (source in sources.take(AnalysisLimits.MAX_SOURCES)) {
                val input = fetch(source)
                if (source is TextSource.Attachment && source.isYaml) {
                    configs += if (input == null) "Could not read the YAML file." else validate(threadId, input)
                    continue
                }
                if (source !is TextSource.Pasted) explicitLog = true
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
            val log = if (hints == null) AnalysisReply.text(results, notes.toList(), explicitLog)
            else hints.render(threadId, results, advice)
            val text = AnalysisReply.combine(configs, log) ?: return
            currentCoroutineContext().ensureActive()
            post(threadId, text)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("The analysis for thread {} failed ({})", threadId, failure.javaClass.simpleName)
        }
    }

    companion object {
        const val PARALLELISM = 2
        const val MAX_PENDING = 16
        const val MAX_PENDING_PER_THREAD = 2
    }
}
