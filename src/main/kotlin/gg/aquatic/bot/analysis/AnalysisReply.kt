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
    private val ZERO_WIDTH_SPACE = 0x200B.toChar()
    private const val MORE = "There is more to find in this log; ask staff to take a look."
    private val HEADERS = listOf(
        "I read the log and found:",
        "I found no problem I know how to fix. What the log shows:",
        "I read it but found no problem I know how to fix.",
    )
    private val MARKDOWN = Regex("[\\\\*_~|\\[\\]()]")
    private val WHITESPACE = Regex("[\\s\\p{Cntrl}]+")

    /**
     * The reply for [results], with [notes] about what could not be done, or null when there is nothing to say: a pasted text
     * that showed nothing stays silent, while a file or link ([explicit]) always gets an answer. The findings come first and
     * the notes, then the facts, fill the room that is left, so a long log can never push the fix out of the message.
     */
    fun text(results: List<AnalysisResult>, notes: List<String>, explicit: Boolean): String? {
        val facts = results.flatMap { it.facts }.distinct()
        val findings = results.flatMap { it.findings }
            .distinctBy { it.ruleId ?: it.explanation }
            .sortedByDescending { it.severity }
            .take(MAX_FINDINGS)
        if (facts.isEmpty() && findings.isEmpty() && !explicit) return null

        var used = HEADERS.maxOf { it.length }
        fun fits(line: String): Boolean = (used + 1 + line.length <= MAX_LENGTH).also { if (it) used += 1 + line.length }

        val shown = ArrayList<String>()
        for ((index, finding) in findings.withIndex()) {
            val reserve = if (index < findings.lastIndex) 1 + MORE.length else 0
            val line = findingLine(finding)
            if (used + 1 + line.length + reserve > MAX_LENGTH) break
            fits(line)
            shown += line
        }
        val more = shown.size < findings.size && fits(MORE)
        val noteLines = notes.mapNotNull { note -> "Note: ${escape(clean(note, MAX_NOTE))}".takeIf(::fits) }
        val factLines = facts.mapNotNull { fact -> "${clean(fact.label, MAX_NOTE)}: `${clean(fact.value, MAX_VALUE)}`".takeIf(::fits) }

        val header = when {
            shown.isNotEmpty() -> HEADERS[0]
            factLines.isNotEmpty() -> HEADERS[1]
            else -> HEADERS[2]
        }
        return (listOf(header) + shown + listOfNotNull(MORE.takeIf { more }) + factLines + noteLines).joinToString("\n")
    }

    /** Keep each file's verdict visible when a message mixes several files and logs. */
    internal fun combine(configs: List<String>, log: String?): String? {
        if (configs.isEmpty()) return log
        val sections = configs.mapIndexed { i, text -> "YAML #${i + 1}: $text" } + listOfNotNull(log)
        val limit = (MAX_LENGTH + 1) / sections.size - 1
        return sections.joinToString("\n") { if (it.length <= limit) it else it.take(limit - 1) + "…" }
    }

    private fun findingLine(finding: Finding): String {
        val line = StringBuilder("- **${label(finding.severity)}:** ${clean(finding.explanation, MAX_TEXT)}\n  Fix: ${clean(finding.fix, MAX_TEXT)}")
        finding.evidence?.let { line.append("\n  Seen in the log: `${clean(it, MAX_VALUE)}`") }
        return line.toString()
    }

    private fun escape(text: String): String = text.replace(MARKDOWN) { "\\" + it.value }

    private fun label(severity: Severity): String = severity.name.lowercase().replaceFirstChar(Char::uppercase)

    private fun clean(text: String, max: Int): String = text
        .replace("`", "")
        .replace(WHITESPACE, " ")
        .trim()
        .take(max)
        .replace("@", "@$ZERO_WIDTH_SPACE")
        .replace("<", "<$ZERO_WIDTH_SPACE")
}
