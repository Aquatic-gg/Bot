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
        val released = versions.filter { normalise(it.name) == key }
        val byVersion = updates
            .mapNotNull { update -> distanceToOwnVersion(update, key, versions)?.let { update to it } }
            .minByOrNull { it.second }
        if (byVersion != null) return byVersion.first
        val title = Regex("(?<![0-9A-Za-z.])v?${Regex.escape(key)}(?![0-9A-Za-z_]|[.+-][0-9A-Za-z])", RegexOption.IGNORE_CASE)
        val named = updates.filter { title.containsMatchIn(it.title) }
        if (released.isEmpty()) return named.maxByOrNull { it.postedAt }
        return named.minByOrNull { update -> released.minOf { Math.abs(update.postedAt - it.releasedAt) } }
    }

    /** Seconds from [update] to the version it belongs to, when that version is the one named [key]; a nearer other version, or a tie with one, owns it instead. */
    private fun distanceToOwnVersion(update: BuiltByBitUpdate, key: String, versions: List<BuiltByBitVersion>): Long? {
        val nearest = versions.minOfOrNull { Math.abs(update.postedAt - it.releasedAt) } ?: return null
        if (nearest > WINDOW_SECONDS) return null
        val owners = versions.filter { Math.abs(update.postedAt - it.releasedAt) == nearest }
        return nearest.takeIf { owners.all { normalise(it.name) == key } }
    }
}
