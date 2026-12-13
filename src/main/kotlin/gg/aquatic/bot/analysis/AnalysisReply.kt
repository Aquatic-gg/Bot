package gg.aquatic.bot.analysis

/**
 * Writes the answer to what an analysis found. Facts, evidence and notes can carry text a stranger wrote into a log, so every
 * value is flattened to one line, loses its backticks and cannot mention anyone, and the whole answer stays within one Discord message.
 */
object AnalysisReply {
    const val MAX_LENGTH = 2_000
    const val MAX_FINDINGS = 5
    private const val MAX_VALUE = 200
    private const val MAX_TEXT = 500
    private const val MAX_NOTE = 100
    private const val ZERO_WIDTH_SPACE = "​"
    private val WHITESPACE = Regex("[\\s\\p{Cntrl}]+")

    /**
     * The reply for [results], with [notes] about what could not be done, or null when there is nothing to say: a pasted text
     * that showed nothing stays silent, while a file or link ([explicit]) always gets an answer.
     */
    fun text(results: List<AnalysisResult>, notes: List<String>, explicit: Boolean): String? {
        val facts = results.flatMap { it.facts }.distinct()
        val findings = results.flatMap { it.findings }
            .distinctBy { it.ruleId ?: it.explanation }
            .sortedByDescending { it.severity }
            .take(MAX_FINDINGS)
        if (facts.isEmpty() && findings.isEmpty() && !explicit) return null
        for (count in findings.size downTo 0) {
            val text = render(facts, findings.take(count), notes, count < findings.size)
            if (text.length <= MAX_LENGTH) return text
        }
        return render(facts, emptyList(), notes, true).take(MAX_LENGTH)
    }

    private fun render(facts: List<Fact>, findings: List<Finding>, notes: List<String>, someDropped: Boolean): String {
        val lines = ArrayList<String>()
        lines += when {
            findings.isNotEmpty() -> "I read the log and found:"
            facts.isNotEmpty() -> "I found no problem I know how to fix. What the log shows:"
            else -> "I read it but found no problem I know how to fix."
        }
        for (finding in findings) {
            val line = StringBuilder("- **${label(finding.severity)}:** ${clean(finding.explanation, MAX_TEXT)}\n  Fix: ${clean(finding.fix, MAX_TEXT)}")
            finding.evidence?.let { line.append("\n  Seen in the log: `${clean(it, MAX_VALUE)}`") }
            lines += line.toString()
        }
        if (someDropped) lines += "There is more to find in this log; ask staff to take a look."
        for (fact in facts) lines += "${clean(fact.label, MAX_NOTE)}: `${clean(fact.value, MAX_VALUE)}`"
        for (note in notes) lines += "Note: ${clean(note, MAX_NOTE)}"
        return lines.joinToString("\n")
    }

    private fun label(severity: Severity): String = severity.name.lowercase().replaceFirstChar(Char::uppercase)

    private fun clean(text: String, max: Int): String = text
        .replace("`", "")
        .replace(WHITESPACE, " ")
        .trim()
        .take(max)
        .replace("@", "@$ZERO_WIDTH_SPACE")
        .replace("<", "<$ZERO_WIDTH_SPACE")
}
