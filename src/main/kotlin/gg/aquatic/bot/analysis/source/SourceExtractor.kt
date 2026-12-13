package gg.aquatic.bot.analysis.source

import gg.aquatic.bot.analysis.AnalysisLimits

/** Picks the texts of a message worth analyzing: log or text files first, then mclo.gs links, then pasted logs. */
object SourceExtractor {
    private const val MIN_LOG_LINES = 3
    private val STACK_FRAME = Regex("""^\s*at [\w$.]+\(""")
    private val LOG_LINE = Regex("""^\s*\[\d{1,2}:\d{2}:\d{2}\s+(INFO|WARN|ERROR|DEBUG)]""")
    private val WHITESPACE = Regex("\\s+")

    /** At most [AnalysisLimits.MAX_SOURCES] distinct sources of a message with [content] and [attachments]. */
    fun from(content: String, attachments: List<TextSource.Attachment>): List<TextSource> {
        val sources = LinkedHashSet<TextSource>()
        attachments.filterTo(sources) { TextFetcher.hasTextExtension(it.name) }
        for (token in content.split(WHITESPACE)) {
            MclogsLink.parse(token.trim('<', '>', '(', ')', '.', ',', '!', '?'))?.let(sources::add)
        }
        if (looksLikeLog(content)) sources.add(TextSource.Pasted(content))
        return sources.take(AnalysisLimits.MAX_SOURCES)
    }

    private fun looksLikeLog(content: String): Boolean {
        var logLines = 0
        for (line in content.lineSequence()) {
            if (STACK_FRAME.containsMatchIn(line)) return true
            if (LOG_LINE.containsMatchIn(line) && ++logLines >= MIN_LOG_LINES) return true
        }
        return false
    }
}
