package gg.aquatic.bot.config

/**
 * How purchases are verified against a marketplace. The token that enables it is [StatsConfig.builtByBitToken], read once.
 * [authScheme] is the word before the token in BuiltByBit's `Authorization` header.
 */
data class MarketplaceConfig(
    val pollMinutes: Int = DEFAULT_POLL_MINUTES,
    val authScheme: String = DEFAULT_AUTH_SCHEME,
) {
    companion object {
        const val DEFAULT_POLL_MINUTES = 15
        const val DEFAULT_AUTH_SCHEME = "Private"
    }
}
