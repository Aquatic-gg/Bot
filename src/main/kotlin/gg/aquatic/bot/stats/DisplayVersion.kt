package gg.aquatic.bot.stats

/**
 * The version to show for a product. A release announced through the webhook leads a marketplace that lags behind it,
 * so it is shown until the marketplace reports a version that changed after the release; from then on the marketplace
 * is the truth again.
 */
object DisplayVersion {
    fun of(stats: ProductStats?): String? {
        if (stats == null) return null
        val market = stats.market
        val release = stats.release ?: return market.version
        val changedAfterRelease = market.versionChangedAt?.isAfter(release.at) == true
        return if (changedAfterRelease && market.version != null) market.version else release.version
    }
}
