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
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * The BuiltByBit creator API, reached only through [fetcher]. An answer is complete or it is not an answer: a failed
 * request, a rate limit, a malformed body or a list of more than [MAX_PAGES] pages is never an empty list, because the
 * poller reads a purchase missing from an answer as a refund.
 *
 * NOT_VERIFIED: no live call was made. The `Authorization: <scheme> <token>` form, the unit of `retry-after` and the
 * `data.stats.max_page` paging follow the published OpenAPI spec and the v1 wrapper. Whether the buyer can see the
 * `external_tid` of their own purchase is not verified either.
 */
class BuiltByBitClient(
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

    /** Every license of [resourceIds] held by [buyerIds], all pages; both lists must be non-empty so the query never asks for everyone. */
    suspend fun licenses(resourceIds: Collection<Long>, buyerIds: Collection<Long>): ProviderResult<List<BuiltByBitLicense>> {
        if (resourceIds.isEmpty() || buyerIds.isEmpty()) return ProviderResult.Failed("no ids to look up")
        if ((resourceIds + buyerIds).any { it < 1 }) return ProviderResult.Failed("invalid id")
        val query = ids("resource_ids", resourceIds) + "&" + ids("buyer_ids", buyerIds)
        return list("licenses", "license", query, BuiltByBitLicenses::read)
    }

    /**
     * The purchases of [resourceIds] by [buyerIds] with one of [externalTids], all pages. The three lists must be non-empty so
     * the query never asks for everyone; a transaction id that is not 1 to 64 letters, digits, `_` or `-` is never put in a query.
     */
    suspend fun purchases(
        resourceIds: Collection<Long>,
        buyerIds: Collection<Long>,
        externalTids: Collection<String>,
    ): ProviderResult<List<BuiltByBitPurchase>> {
        if (resourceIds.isEmpty() || buyerIds.isEmpty() || externalTids.isEmpty()) return ProviderResult.Failed("no ids to look up")
        if ((resourceIds + buyerIds).any { it < 1 } || externalTids.any { !TRANSACTION.matches(it) }) return ProviderResult.Failed("invalid id")
        val query = listOf(ids("resource_ids", resourceIds), ids("buyer_ids", buyerIds), names("external_tids", externalTids)).joinToString("&")
        return list("purchases", "purchase", query, BuiltByBitPurchase::read)
    }

    /** Every review of [resourceId], all pages. */
    suspend fun reviews(resourceId: Long): ProviderResult<List<BuiltByBitReview>> {
        if (resourceId < 1) return ProviderResult.Failed("invalid id")
        return list("reviews", "review", ids("resource_ids", listOf(resourceId)), BuiltByBitReview::read)
    }

    private suspend fun <T : Any> list(
        endpoint: String,
        noun: String,
        query: String,
        reader: (JsonElement) -> T?,
    ): ProviderResult<List<T>> {
        val all = ArrayList<T>()
        var page = 1
        var maxPage = 1
        while (page <= maxPage) {
            val answer = when (val result = page(endpoint, noun, query, page, reader)) {
                is ProviderResult.Ok -> result.value
                is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
                is ProviderResult.Failed -> return result
                ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
            }
            all += answer.rows
            maxPage = answer.maxPage
            if (maxPage > MAX_PAGES) return ProviderResult.Failed("too many pages", unreadable = true)
            page++
        }
        return ProviderResult.Ok(all)
    }

    private suspend fun <T : Any> page(
        endpoint: String,
        noun: String,
        query: String,
        page: Int,
        reader: (JsonElement) -> T?,
    ): ProviderResult<Page<T>> {
        val url = "$BASE/$endpoint?$query&page=$page&per_page=$PER_PAGE"
        val request = FetchRequest(url, HOSTS, headers = mapOf("Authorization" to authorization))
        return when (val result = fetcher.fetch(request)) {
            is FetchResult.Ok -> parse(result.body, endpoint, noun, reader)
            is FetchResult.Status -> when (result.code) {
                HTTP_TOO_MANY_REQUESTS -> ProviderResult.RateLimited(clampRetry(result.retryAfter))
                HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> ProviderResult.Failed("unauthorized")
                else -> ProviderResult.Failed("http ${result.code}")
            }
            is FetchResult.Refused -> ProviderResult.Failed("refused: ${result.reason}")
            FetchResult.TooLarge -> ProviderResult.Failed("body too large")
            FetchResult.Timeout -> ProviderResult.Failed("timeout")
            is FetchResult.Failed -> ProviderResult.Failed("request failed: ${result.exceptionClass}")
        }
    }

    private fun <T : Any> parse(body: ByteArray, endpoint: String, noun: String, reader: (JsonElement) -> T?): ProviderResult<Page<T>> {
        val root = JsonFields.parse(body) as? JsonObject ?: return ProviderResult.Failed("malformed body")
        if ((root["result"] as? JsonPrimitive)?.contentOrNull == "error") {
            val code = (JsonFields.member(root, "error", "code") as? JsonPrimitive)?.contentOrNull
            return ProviderResult.Failed("api error ${code?.takeIf { ERROR_CODE.matches(it) } ?: "unknown"}")
        }
        val rows = JsonFields.array(JsonFields.member(root, "data", endpoint)) ?: return ProviderResult.Failed("malformed body")
        val maxPage = JsonFields.count(JsonFields.member(root, "data", "stats", "max_page")) ?: return ProviderResult.Failed("malformed body")
        val read = rows.map { reader(it) ?: return ProviderResult.Failed("malformed $noun", unreadable = true) }
        return ProviderResult.Ok(Page(read, maxPage.coerceAtLeast(1)))
    }

    // Only validated longs reach the query, and the brackets of the array parameters are encoded because a URI refuses them.
    private fun ids(name: String, values: Collection<Long>) = values.distinct().sorted().joinToString("&") { "$name%5B%5D=$it" }

    private fun names(name: String, values: Collection<String>) = values.distinct().sorted().joinToString("&") { "$name%5B%5D=$it" }

    override fun toString() = "BuiltByBitClient"

    private class Page<T>(val rows: List<T>, val maxPage: Int)

    companion object {
        const val MAX_PAGES = 20

        const val HOST = "api.builtbybit.com"
        private const val BASE = "https://$HOST/v2/resources/creator"
        private const val PER_PAGE = 100
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val MILLISECOND_THRESHOLD_SECONDS = 3_600L
        private val HOSTS = setOf(HOST)
        private val TRANSACTION = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val ERROR_CODE = Regex("^[A-Za-z0-9_.-]{1,40}$")
        private val DEFAULT_WAIT = 60.seconds
        private val MIN_WAIT = 1.seconds
        private val MAX_WAIT = 15.minutes

        /**
         * What the shared fetcher pauses [host] for after a `Retry-After` of [asked] seconds, applied before its own one-hour
         * cap. BuiltByBit's unit is unconfirmed, so a figure over an hour on its host is read as milliseconds; the result
         * stays within 1 second and 15 minutes. Other hosts keep what they asked.
         */
        fun retryAfterOf(host: String, asked: KotlinDuration): KotlinDuration {
            if (host != HOST) return asked
            val seconds = asked.inWholeSeconds
            val read = if (seconds > MILLISECOND_THRESHOLD_SECONDS) (seconds / 1_000).seconds else seconds.seconds
            return read.coerceIn(MIN_WAIT, MAX_WAIT)
        }

        /** How long to pause after a 429: what the fetcher measured, or a minute when it measured nothing, within 1 second and 15 minutes. */
        fun clampRetry(asked: KotlinDuration?): Duration =
            Duration.ofSeconds((asked ?: DEFAULT_WAIT).coerceIn(MIN_WAIT, MAX_WAIT).inWholeSeconds)
    }
}
