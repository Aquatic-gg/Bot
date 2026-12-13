package gg.aquatic.bot.stats.fetch

/**
 * One GET. Only hosts in [allowedHosts] are ever contacted, the first request and every redirect alike. [headers] are
 * sent to the first host only, so a token never follows a redirect elsewhere.
 */
class FetchRequest(
    val url: String,
    val allowedHosts: Set<String>,
    val maxBytes: Int = DEFAULT_MAX_BYTES,
    val headers: Map<String, String> = emptyMap(),
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    // The URL may carry an id and the headers a token; neither belongs in a log line.
    override fun toString() = "FetchRequest(hosts=$allowedHosts)"

    companion object {
        const val DEFAULT_MAX_BYTES = 256 * 1024
    }
}
