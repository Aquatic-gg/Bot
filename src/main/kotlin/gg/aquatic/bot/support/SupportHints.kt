package gg.aquatic.bot.support

import gg.aquatic.bot.analysis.AnalysisResult
import kotlin.time.TimeSource

class SupportHints(private val time: TimeSource = TimeSource.Monotonic) {
    private val recent = LinkedHashMap<Pair<Long, String>, kotlin.time.TimeMark>()

    @Synchronized
    fun render(thread: Long, results: List<AnalysisResult>, extra: String?): String? {
        // Only bundled fixes and preselected prompts may leave the analyzer. Even fact values can contain secrets.
        val advice = listOfNotNull(extra) + results.flatMap { it.findings }
            .sortedByDescending { it.severity }
            .map { it.fix.take(400) }
        val fresh = advice.distinct().filter { text ->
            val previous = recent[thread to text]
            previous == null || previous.elapsedNow().inWholeMinutes >= 15
        }.take(4)
        if (fresh.isEmpty()) return null
        for (text in fresh) {
            recent[thread to text] = time.markNow()
            if (recent.size > 4096) recent.remove(recent.keys.first())
        }
        return fresh.joinToString("\n") { "- $it" }
    }
}
