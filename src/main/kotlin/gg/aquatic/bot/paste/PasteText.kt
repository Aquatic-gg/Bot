package gg.aquatic.bot.paste

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.analysis.source.TextSource

internal object PasteText {
    private const val LIMIT = 128 * 1024
    private val credential = Regex(
        """(?i)password|passwd|passphrase|secret|token|authorization|cookie|bearer\b|(?:api|access|license|private)[ _-]?key|""" +
            """\b(?:pwd|pass|key|auth)\b(?=[\s"']*(?:[:=#]|$))""",
    )
    private val inlineValue = Regex("""["']?\s*[:=]\s*[a-zA-Z0-9._+/=-]+\s*""")
    private val secret = Regex(
        """(?i)https?://|jdbc:|github_pat_|gh[pousr]_|sk-|""" +
            """[a-z0-9_-]{20,32}\.[a-z0-9_-]{6,32}\.[a-z0-9_-]{20}""",
    )
    private val identifier = Regex(
        """@|\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b|""" +
            """\d{15,}|(?:\d{1,3}\.){3}\d{1,3}|(?:[0-9a-fA-F]{1,4}:){3}|::|""" +
            """[a-zA-Z0-9_+-]{32,}|(?i)[/\\](?:users|home)[/\\]""",
    )

    suspend fun read(file: TextSource.Attachment, fetch: suspend (TextSource.Attachment) -> AnalysisInput?): String? {
        if (file.size !in 1L..LIMIT.toLong() || !TextFetcher.hasTextExtension(file.name)) return null
        val input = fetch(file) ?: return null
        if (input.incomplete) return null
        val text = input.lines.joinToString("\n")
        if (text.isBlank()) return null
        if (text.any { it == '\uFFFD' || (it.isISOControl() && it != '\n' && it != '\t') }) return null
        if (text.contains("-----BEGIN", ignoreCase = true)) return null
        if (hasAmbiguousCredential(input.lines)) return null
        return input.lines.joinToString("\n") { line ->
            if (credential.containsMatchIn(line) || secret.containsMatchIn(line) || identifier.containsMatchIn(line)) {
                "[redacted]"
            } else line
        }.takeIf { it.toByteArray().size <= LIMIT }
    }

    // Unknown text formats have no reliable end marker for a nested or continued credential.
    private fun hasAmbiguousCredential(lines: List<String>): Boolean {
        var previousSuffix: String? = null
        for (line in lines) {
            if (line.isBlank()) continue
            if (previousSuffix != null && (line.first().isWhitespace() || !inlineValue.matches(previousSuffix))) return true
            val marker = credential.find(line)
            previousSuffix = marker?.let { line.substring(it.range.last + 1) }
        }
        return false
    }
}
