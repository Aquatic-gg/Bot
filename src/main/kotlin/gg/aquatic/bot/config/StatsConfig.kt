package gg.aquatic.bot.config

/**
 * How product numbers are fetched. Both tokens are optional and used as request headers, so they are never printed:
 * [builtByBitToken] enables BuiltByBit, [githubToken] only lifts GitHub's low anonymous quota.
 */
data class StatsConfig(
    val refreshMinutes: Int = DEFAULT_REFRESH_MINUTES,
    val builtByBitToken: String? = null,
    val githubToken: String? = null,
) {
    override fun toString(): String =
        "StatsConfig(refreshMinutes=$refreshMinutes, builtByBitToken=${redacted(builtByBitToken)}, githubToken=${redacted(githubToken)})"

    private fun redacted(token: String?) = if (token == null) "none" else "<redacted>"

    companion object {
        const val DEFAULT_REFRESH_MINUTES = 60
    }
}
