package gg.aquatic.bot.paste

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.analysis.source.TextSource

internal object PasteText {
    private const val LIMIT = 128 * 1024
    private val secret = Regex(
        """(?i)password|passwd|passphrase|secret|token|authorization|cookie|bearer\s|(?:api|access|license|private)[ _-]?key|""" +
            """\b(?:pwd|pass|key|auth)\b["']?\s*[:=]|https?://|jdbc:|github_pat_|gh[pousr]_|sk-|""" +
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
        return input.lines.joinToString("\n") { line ->
            if (secret.containsMatchIn(line) || identifier.containsMatchIn(line)) "[redacted]" else line
        }.takeIf { it.toByteArray().size <= LIMIT }
    }
}
