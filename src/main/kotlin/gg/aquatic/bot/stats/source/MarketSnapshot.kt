package gg.aquatic.bot.stats.source

/** What a marketplace reports about a product; each part is null or empty when the provider did not say. */
data class MarketSnapshot(
    val version: String?,
    val mcVersions: List<String>,
    val rating: Double?,
    val reviews: Int?,
)
