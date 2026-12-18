package gg.aquatic.bot.release

import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdate
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitVersion
import java.util.Locale

/**
 * Finds the BuiltByBit update that belongs to exactly one release tag. It never answers with "the newest update" as such:
 * no match is null, so a release is never announced with the changelog of another version.
 */
internal object ChangelogMatch {
    /** An update posted within this many seconds of its version's release belongs to that version. */
    const val WINDOW_SECONDS = 600L

    fun pick(tag: String, versions: List<BuiltByBitVersion>, updates: List<BuiltByBitUpdate>): BuiltByBitUpdate? {
        val key = tag.trim().removePrefix("v").removePrefix("V")
        if (key.isEmpty()) return null
        val lowered = key.lowercase(Locale.ROOT)
        val released = versions.filter { it.name.trim().removePrefix("v").removePrefix("V").lowercase(Locale.ROOT) == lowered }
        val byVersion = updates
            .flatMap { update -> released.map { version -> update to Math.abs(update.postedAt - version.releasedAt) } }
            .filter { it.second <= WINDOW_SECONDS }
            .minByOrNull { it.second }
        if (byVersion != null) return byVersion.first
        val title = Regex("(?<![0-9A-Za-z.])v?${Regex.escape(key)}(?![0-9A-Za-z]|\\.[0-9])", RegexOption.IGNORE_CASE)
        return updates.filter { title.containsMatchIn(it.title) }.maxByOrNull { it.postedAt }
    }
}
