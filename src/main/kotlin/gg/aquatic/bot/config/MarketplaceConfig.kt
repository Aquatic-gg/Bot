package gg.aquatic.bot.config

/**
 * [StatsConfig.builtByBitToken] and [voxelApiKey] enable the two providers independently.
 * [authScheme] is the word before the token in BuiltByBit's `Authorization` header.
 */
data class MarketplaceConfig(
    val pollMinutes: Int = DEFAULT_POLL_MINUTES,
    val authScheme: String = DEFAULT_AUTH_SCHEME,
    val oauth: BuiltByBitOAuth? = null,
    val voxelApiKey: String? = null,
) {
    override fun toString() = "MarketplaceConfig(pollMinutes=$pollMinutes, authScheme=$authScheme)"

    companion object {
        const val DEFAULT_POLL_MINUTES = 15
        const val DEFAULT_AUTH_SCHEME = "Private"

        /** The one rule for [authScheme], shared by the environment check and the client that puts it in a header. */
        val AUTH_SCHEME = Regex("[A-Za-z]{1,20}")
    }
}
