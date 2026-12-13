package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.source.TextSource

/**
 * Reads one untrusted text and reports what it found. The text is data: an analyzer never executes, evaluates
 * or follows anything in it, and it checks [Deadline] while matching patterns, the work that can grow without bound. Reading
 * the environment and stack traces does not check it: those steps are bounded by the line length and line count limits.
 */
interface Analyzer {
    val name: String

    /** Whether this analyzer can read a text that came from [source]. */
    fun accepts(source: TextSource): Boolean

    /** Analyzes [input]; throws nothing for hostile input, a timeout is reported as a partial result. */
    fun analyze(input: AnalysisInput, deadline: Deadline): AnalysisResult
}
