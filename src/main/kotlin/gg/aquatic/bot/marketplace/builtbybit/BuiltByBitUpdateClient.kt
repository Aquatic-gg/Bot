package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.config.MarketplaceConfig
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import gg.aquatic.bot.stats.source.JsonFields
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads the updates and the versions of one BuiltByBit resource through [fetcher]. Each read is the first page and, when
 * there are more, the last page, so the newest and the oldest rows are both seen whatever order the server sorts in and a
 * read never costs more than two requests. A failed request, a rate limit, a malformed body or a row of another resource is
 * never an empty list, because an empty list means "no update yet".
 *
 * NOT_VERIFIED: the paths [UPDATES] and [VERSIONS] and the row fields are assumed from the other creator endpoints (the
 * documentation is not reachable without a key). A wrong shape gives [ProviderResult.Failed], never a wrong changelog.
 * Everything that depends on the assumption is in [BuiltByBitUpdate], [BuiltByBitVersion] and this companion.
 */
class BuiltByBitUpdateClient(
    private val fetcher: Fetcher,
    token: String,
    scheme: String = MarketplaceConfig.DEFAULT_AUTH_SCHEME,
) {
    private val authorization: String

    init {
        require(token.isNotBlank()) { "The BuiltByBit token is blank" }
        require(MarketplaceConfig.AUTH_SCHEME.matches(scheme)) { "The BuiltByBit authorization scheme must be 1 to 20 letters" }
        authorization = "$scheme $token"
    }

    suspend fun updates(resourceId: Long): ProviderResult<List<BuiltByBitUpdate>> =
        read(UPDATES, resourceId, BuiltByBitUpdate::read, BuiltByBitUpdate::resourceId, BuiltByBitUpdate::updateId)

    suspend fun versions(resourceId: Long): ProviderResult<List<BuiltByBitVersion>> =
        read(VERSIONS, resourceId, BuiltByBitVersion::read, BuiltByBitVersion::resourceId, BuiltByBitVersion::versionId)

    private suspend fun <T : Any> read(
        endpoint: String,
        resourceId: Long,
        reader: (JsonElement) -> T?,
        resourceOf: (T) -> Long,
        idOf: (T) -> Long,
    ): ProviderResult<List<T>> {
        if (resourceId < 1) return ProviderResult.Failed("invalid id")
        val first = when (val result = page(endpoint, resourceId, 1, reader, resourceOf)) {
            is ProviderResult.Ok -> result.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> return result
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        if (first.maxPage <= 1) return ProviderResult.Ok(first.rows)
        val last = when (val result = page(endpoint, resourceId, first.maxPage, reader, resourceOf)) {
            is ProviderResult.Ok -> result.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> return result
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        if (last.maxPage != first.maxPage || last.total != first.total || last.perPage != first.perPage) {
            return ProviderResult.Failed("inconsistent pagination", unreadable = true)
        }
        return ProviderResult.Ok((first.rows + last.rows).distinctBy(idOf))
    }

    private suspend fun <T : Any> page(
        endpoint: String,
        resourceId: Long,
        page: Int,
        reader: (JsonElement) -> T?,
        resourceOf: (T) -> Long,
    ): ProviderResult<Page<T>> {
        val url = "$BASE/$endpoint?resource_ids=$resourceId&page=$page&per_page=$PER_PAGE"
        val request = FetchRequest(url, setOf(BuiltByBitClient.HOST), maxBytes = MAX_BYTES, headers = mapOf("Authorization" to authorization))
        return when (val result = fetcher.fetch(request)) {
            is FetchResult.Ok -> parse(result.body, endpoint, page, reader, resourceOf, resourceId)
            is FetchResult.Status -> when (result.code) {
                HTTP_TOO_MANY_REQUESTS -> ProviderResult.RateLimited(BuiltByBitClient.clampRetry(result.retryAfter))
                HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> ProviderResult.Failed("unauthorized")
                else -> ProviderResult.Failed("http ${result.code}")
            }
            is FetchResult.Refused -> ProviderResult.Failed("refused: ${result.reason}")
            FetchResult.TooLarge -> ProviderResult.Failed("body too large")
            FetchResult.Timeout -> ProviderResult.Failed("timeout")
            is FetchResult.Failed -> ProviderResult.Failed("request failed: ${result.exceptionClass}")
        }
    }

    private fun <T : Any> parse(
        body: ByteArray,
        endpoint: String,
        page: Int,
        reader: (JsonElement) -> T?,
        resourceOf: (T) -> Long,
        resourceId: Long,
    ): ProviderResult<Page<T>> {
        val root = JsonFields.parse(body) as? JsonObject ?: return ProviderResult.Failed("malformed body")
        if (root["result"] == JsonPrimitive("error")) {
            val code = JsonFields.member(root, "error", "code")
            val limited = RATE_LIMIT_CODES.any { code == JsonPrimitive(it) }
            return if (limited) ProviderResult.RateLimited(BuiltByBitClient.clampRetry(null)) else ProviderResult.Failed("api error")
        }
        if (root["result"] != JsonPrimitive("success")) return ProviderResult.Failed("malformed body")
        val rows = JsonFields.array(JsonFields.member(root, "data", endpoint)) ?: return ProviderResult.Failed("malformed body")
        val invalid = ProviderResult.Failed("inconsistent pagination", unreadable = true)
        val stats = JsonFields.member(root, "data", "stats") as? JsonObject ?: return invalid
        val maxPage = count(stats["max_page"]) ?: return invalid
        val perPage = count(stats["per_page"])?.takeIf { it in 1..PER_PAGE } ?: return invalid
        val total = count(stats["total"]) ?: return invalid
        if (count(stats["page"]) != page || page > maxPage.coerceAtLeast(1)) return invalid
        if (maxPage != (total + perPage - 1) / perPage || rows.size != minOf(perPage, total - (page - 1) * perPage)) return invalid
        val read = rows.map { reader(it) ?: return ProviderResult.Failed("malformed $endpoint row", unreadable = true) }
        if (read.any { resourceOf(it) != resourceId }) return ProviderResult.Failed("row of another resource", unreadable = true)
        return ProviderResult.Ok(Page(read, maxPage, total, perPage))
    }

    private fun count(value: JsonElement?): Int? =
        (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.takeIf { COUNT.matches(it) }?.toIntOrNull()

    override fun toString() = "BuiltByBitUpdateClient"

    private class Page<T>(val rows: List<T>, val maxPage: Int, val total: Int, val perPage: Int)

    companion object {
        /** NOT_VERIFIED endpoint names, also the key of the row array in `data`. */
        const val UPDATES = "updates"
        const val VERSIONS = "versions"

        private const val BASE = "https://${BuiltByBitClient.HOST}/v2/resources/creator"
        private const val PER_PAGE = 100
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val RATE_LIMIT_CODES = setOf("rate_limited", "RateLimitExceededError")
        private val COUNT = Regex("0|[1-9][0-9]{0,9}")
    }
}
