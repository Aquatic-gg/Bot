package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.AnalysisResult
import gg.aquatic.bot.analysis.AnalysisTimeout
import gg.aquatic.bot.analysis.Analyzer
import gg.aquatic.bot.analysis.Deadline
import gg.aquatic.bot.analysis.DeadlineCharSequence
import gg.aquatic.bot.analysis.Fact
import gg.aquatic.bot.analysis.Finding
import gg.aquatic.bot.analysis.source.TextSource

/** Reads a server log: the environment and first stack trace as facts, and one finding per [LogRule] whose pattern matches a line. */
class LogAnalyzer(private val catalog: LogRuleCatalog) : Analyzer {
    override val name: String = "log"

    override fun accepts(source: TextSource): Boolean = when (source) {
        is TextSource.Attachment -> !source.isYaml
        is TextSource.Mclogs, is TextSource.Pasted -> true
    }

    override fun analyze(input: AnalysisInput, deadline: Deadline): AnalysisResult {
        val facts = ArrayList<Fact>(EnvironmentDetector.detect(input.lines).toFacts())
        StackTraceExtractor.extract(input.lines).firstOrNull()?.let { trace ->
            facts += Fact("Root cause", listOfNotNull(trace.rootCause, trace.rootCauseMessage).joinToString(": "))
            trace.firstNonJdkFrame?.let { facts += Fact("Failing code", it) }
        }
        val findings = ArrayList<Finding>()
        var partial = false
        try {
            for (rule in catalog.rules) {
                val line = firstMatch(rule, input.lines, deadline) ?: continue
                findings += Finding(rule.id, rule.product, rule.severity, rule.explanation, rule.fix, line.trim().take(MAX_EVIDENCE))
            }
        } catch (_: AnalysisTimeout) {
            partial = true
        }
        return AnalysisResult(facts, findings, partial)
    }

    private fun firstMatch(rule: LogRule, lines: List<String>, deadline: Deadline): String? {
        for (line in lines) {
            deadline.check()
            if (rule.pattern.containsMatchIn(DeadlineCharSequence(line, deadline))) return line
        }
        return null
    }

    private companion object {
        const val MAX_EVIDENCE = 200
    }
}
