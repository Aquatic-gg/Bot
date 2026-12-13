package gg.aquatic.bot.faq

import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import java.util.Locale

/** Autocomplete over the FAQ entries: plain substring matching, ranked, at most [OptionData.MAX_CHOICES]. */
internal object FaqSearch {
    private const val MAX_QUERY = 100

    /** Choices named by the question with the entry id as value; [product] null means every product. */
    fun choices(entries: List<FaqEntry>, product: String?, query: String): List<Command.Choice> {
        val needle = query.trim().take(MAX_QUERY).lowercase(Locale.ROOT)
        val pool = if (product == null) entries else entries.filter { it.product == product }
        val ranked = if (needle.isEmpty()) {
            pool.sortedWith(compareBy({ it.product }, { it.question.lowercase(Locale.ROOT) }))
        } else {
            pool.mapNotNull { entry -> rank(entry, needle)?.let { it to entry } }
                .sortedWith(compareBy({ it.first }, { it.second.question.lowercase(Locale.ROOT) }))
                .map { it.second }
        }
        return ranked.take(OptionData.MAX_CHOICES).map { Command.Choice(it.question, it.id) }
    }

    private fun rank(entry: FaqEntry, needle: String): Int? {
        val question = entry.question.lowercase(Locale.ROOT)
        val at = question.indexOf(needle)
        return when {
            at == 0 -> 0
            at > 0 && wordStart(question, needle) -> 1
            at > 0 -> 2
            entry.id.contains(needle) -> 3
            else -> null
        }
    }

    private fun wordStart(question: String, needle: String): Boolean {
        var from = question.indexOf(needle)
        while (from >= 0) {
            if (from == 0 || !question[from - 1].isLetterOrDigit()) return true
            from = question.indexOf(needle, from + 1)
        }
        return false
    }
}
