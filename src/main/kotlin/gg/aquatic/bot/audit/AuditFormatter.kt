package gg.aquatic.bot.audit

import net.dv8tion.jda.api.utils.MarkdownSanitizer

/** Renders a history page as one Discord message of at most [MAX_LENGTH] characters, dropping the oldest lines first. */
internal object AuditFormatter {
    const val MAX_LENGTH = 2000
    private const val MAX_LINE = 300
    private const val HEADER_RESERVE = 50

    fun format(page: AuditPage): String {
        if (page.entries.isEmpty()) return "No audit entries."
        val lines = page.entries.map(::line)
        if (page.older == 0L && lines.sumOf { it.length + 1 } - 1 <= MAX_LENGTH) return lines.joinToString("\n")

        var used = 0
        var kept = 0
        for (line in lines.asReversed()) {
            if (used + line.length + 1 > MAX_LENGTH - HEADER_RESERVE) break
            used += line.length + 1
            kept++
        }
        val hidden = page.older + (lines.size - kept)
        val header = if (hidden == 1L) "1 older entry not shown" else "$hidden older entries not shown"
        return (listOf(header) + lines.takeLast(kept)).joinToString("\n")
    }

    private fun line(entry: AuditEntry): String {
        val changed = changedKeys(entry.before, entry.after)
        val keys = if (changed.isEmpty()) "" else " (${changed.joinToString(", ")})"
        val reason = MarkdownSanitizer.escape(entry.reason.replace(Regex("\\s+"), " "))
        val text = "<t:${entry.occurredAt.toEpochSecond()}:f> ${actor(entry.actor)} ${entry.action.value}: $reason$keys"
        return if (text.length <= MAX_LINE) text else text.take(MAX_LINE - 1) + "…"
    }

    private fun actor(actor: Actor?): String = when (actor) {
        is Actor.Staff -> "<@${actor.discordUserId}>"
        is Actor.System -> actor.source
        null -> "erased"
    }

    private fun changedKeys(before: Snapshot?, after: Snapshot?): List<String> {
        val old = before?.values.orEmpty()
        val new = after?.values.orEmpty()
        return (old.keys + new.keys).filter { old[it] != new[it] || (it in old) != (it in new) }.sorted()
    }
}
