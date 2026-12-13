package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.Deadline
import gg.aquatic.bot.analysis.Severity
import gg.aquatic.bot.analysis.source.TextSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogAnalyzerTest {
    private fun rule(id: String, pattern: String) = LogRule(id, Regex(pattern), "general", Severity.ERROR, "explanation of $id", "fix of $id")

    @Test
    fun `a pattern that never finishes stops the analysis as partial and keeps earlier findings`() {
        var now = 0L
        val deadline = Deadline(2_000_000_000L) { now += 1_000_000L; now }
        val analyzer = LogAnalyzer(LogRuleCatalog(listOf(rule("memory", "OutOfMemoryError"), rule("catastrophic", "(a+)+$"), rule("late", "never"))))
        val input = AnalysisInput("hostile.log", listOf("java.lang.OutOfMemoryError: heap", "a".repeat(2000) + "!"), false)

        val result = analyzer.analyze(input, deadline)

        assertTrue(result.partial)
        assertEquals(listOf("memory"), result.findings.map { it.ruleId })
    }

    @Test
    fun `only the first matching line of a rule is reported and cut to 200 characters`() {
        val analyzer = LogAnalyzer(LogRuleCatalog(listOf(rule("memory", "OutOfMemoryError"))))
        val long = "java.lang.OutOfMemoryError: " + "x".repeat(500)
        val result = analyzer.analyze(AnalysisInput("a.log", listOf("fine", long, "java.lang.OutOfMemoryError: second"), false), Deadline.ofMillis())

        val finding = result.findings.single()
        assertEquals(long.take(200), finding.evidence)
        assertFalse(result.partial)
    }

    @Test
    fun `every kind of source is accepted`() {
        val analyzer = LogAnalyzer(LogRuleCatalog(emptyList()))
        assertTrue(analyzer.accepts(TextSource.Attachment("latest.log", 10, "https://cdn.discordapp.com/x")))
        assertTrue(analyzer.accepts(TextSource.Mclogs("Ab12")))
        assertTrue(analyzer.accepts(TextSource.Pasted("text")))
    }
}
