package gg.aquatic.bot.ticket

import gg.aquatic.bot.stats.DisplayVersion
import gg.aquatic.bot.stats.StatsStore

/**
 * The latest version of a product for the ticket hint, read from the stored stats the refresher keeps. It makes no
 * request of its own, so a staff-typed URL is never fetched from a ticket, and an unknown product has no answer.
 */
class VersionLookup(private val stats: StatsStore) {
    /** The version to show for [productId], or null when nothing is stored for it. */
    suspend fun latest(productId: Long): String? = DisplayVersion.of(stats.find(productId))
}
