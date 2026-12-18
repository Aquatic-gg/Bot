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

    /** The tag without a leading `v`, lower-cased: how a tag and a BuiltByBit version name are compared. */
    fun normalise(name: String): String = name.trim().removePrefix("v").removePrefix("V").lowercase(Locale.ROOT)

    fun pick(tag: String, versions: List<BuiltByBitVersion>, updates: List<BuiltByBitUpdate>): BuiltByBitUpdate? {
        val key = normalise(tag)
        if (key.isEmpty()) return null
        val byVersion = updates
            .filter { update -> owners(update, versions).let { it.isNotEmpty() && it.all { version -> normalise(version.name) == key } } }
            .minByOrNull { update -> versions.minOf { Math.abs(update.postedAt - it.releasedAt) } }
        if (byVersion != null) return byVersion
        // An update a version owns is that version's changelog, whatever other version its title mentions.
        val title = Regex("(?<![0-9A-Za-z.])v?${Regex.escape(key)}(?![0-9A-Za-z_]|[.+-][0-9A-Za-z])", RegexOption.IGNORE_CASE)
        val named = updates.filter { title.containsMatchIn(it.title) && owners(it, versions).isEmpty() }
        val released = versions.filter { normalise(it.name) == key }
        if (released.isEmpty()) return named.maxByOrNull { it.postedAt }
        return named.minByOrNull { update -> released.minOf { Math.abs(update.postedAt - it.releasedAt) } }
    }

    /**
     * The versions [update] belongs to: those released nearest to it, within [WINDOW_SECONDS]. More than one is a tie,
     * which no single version wins; none means the update stands alone and only its title can tell its version.
     */
    private fun owners(update: BuiltByBitUpdate, versions: List<BuiltByBitVersion>): List<BuiltByBitVersion> {
        val nearest = versions.minOfOrNull { Math.abs(update.postedAt - it.releasedAt) } ?: return emptyList()
        if (nearest > WINDOW_SECONDS) return emptyList()
        return versions.filter { Math.abs(update.postedAt - it.releasedAt) == nearest }
    }
}
