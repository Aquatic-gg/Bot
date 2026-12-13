package gg.aquatic.bot.stats

/** Everything stored about one product's live numbers; each group is written on its own, so none overwrites another. */
data class ProductStats(
    val productId: Long,
    val market: MarketStats = MarketStats(),
    val servers: ServerStats = ServerStats(),
    val release: ReleaseStats? = null,
)
