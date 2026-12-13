package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import gg.aquatic.bot.stats.source.JsonFields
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
 * `data.stats.max_page` paging follow the published OpenAPI spec and the v1 wrapper.
 */
class BuiltByBitClient(
    private val fetcher: Fetcher,
    token: String,
    scheme: String = DEFAULT_SCHEME,
) {
    private val authorization: String

    init {
        require(token.isNotBlank()) { "The BuiltByBit token is blank" }
        require(SCHEME.matches(scheme)) { "The BuiltByBit authorization scheme must match ${SCHEME.pattern}" }
        authorization = "$scheme $token"
    }

    /** Every license of [resourceIds] held by [buyerIds], all pages; both lists must be non-empty so the query never asks for everyone. */
    suspend fun licenses(resourceIds: Collection<Long>, buyerIds: Collection<Long>): ProviderResult<List<BuiltByBitLicense>> {
        if (resourceIds.isEmpty() || buyerIds.isEmpty()) return ProviderResult.Failed("no ids to look up")
        if ((resourceIds + buyerIds).any { it < 1 }) return ProviderResult.Failed("invalid id")
        val query = ids("resource_ids", resourceIds) + "&" + ids("buyer_ids", buyerIds)
        val all = ArrayList<BuiltByBitLicense>()
        var page = 1
        var maxPage = 1
        while (page <= maxPage) {
            val answer = when (val result = page(query, page)) {
                is ProviderResult.Ok -> result.value
                is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
                is ProviderResult.Failed -> return ProviderResult.Failed(result.reason)
                ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
            }
            all += answer.licenses
            maxPage = answer.maxPage
            if (maxPage > MAX_PAGES) return ProviderResult.Failed("too many pages")
            page++
        }
        return ProviderResult.Ok(all)
    }

    private suspend fun page(query: String, page: Int): ProviderResult<Page> {
        val url = "$BASE/licenses?$query&page=$page&per_page=$PER_PAGE"
        val request = FetchRequest(url, HOSTS, headers = mapOf("Authorization" to authorization))
        return when (val result = fetcher.fetch(request)) {
            is FetchResult.Ok -> parse(result.body)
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

    private fun parse(body: ByteArray): ProviderResult<Page> {
        val root = JsonFields.parse(body) as? JsonObject ?: return ProviderResult.Failed("malformed body")
        if ((root["result"] as? JsonPrimitive)?.contentOrNull == "error") {
            val code = (JsonFields.member(root, "error", "code") as? JsonPrimitive)?.contentOrNull
            return ProviderResult.Failed("api error ${code?.takeIf { ERROR_CODE.matches(it) } ?: "unknown"}")
        }
        val rows = JsonFields.array(JsonFields.member(root, "data", "licenses")) ?: return ProviderResult.Failed("malformed body")
        val maxPage = JsonFields.count(JsonFields.member(root, "data", "stats", "max_page")) ?: return ProviderResult.Failed("malformed body")
        val licenses = rows.map { BuiltByBitLicenses.read(it) ?: return ProviderResult.Failed("malformed license") }
        return ProviderResult.Ok(Page(licenses, maxPage.coerceAtLeast(1)))
    }

    // Only validated longs reach the query, and the brackets of the array parameters are encoded because a URI refuses them.
    private fun ids(name: String, values: Collection<Long>) = values.distinct().sorted().joinToString("&") { "$name%5B%5D=$it" }

    override fun toString() = "BuiltByBitClient"

    private class Page(val licenses: List<BuiltByBitLicense>, val maxPage: Int)

    companion object {
        const val DEFAULT_SCHEME = "Private"
        const val MAX_PAGES = 20

        private const val HOST = "api.builtbybit.com"
        private const val BASE = "https://$HOST/v2/resources/creator"
        private const val PER_PAGE = 100
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val MILLISECOND_THRESHOLD_SECONDS = 3_600L
        private val HOSTS = setOf(HOST)
        private val SCHEME = Regex("^[A-Za-z]{1,20}$")
        private val ERROR_CODE = Regex("^[A-Za-z0-9_.-]{1,40}$")
        private val DEFAULT_WAIT = 60.seconds
        private val MIN_WAIT = 1.seconds
        private val MAX_WAIT = 15.minutes

        /**
         * How long to pause after a 429. BuiltByBit's `retry-after` unit is unconfirmed, so a figure over an hour is read as
         * milliseconds; the result stays within 1 second and 15 minutes whatever the host asks.
         */
        fun clampRetry(asked: KotlinDuration?): Duration {
            val seconds = asked?.inWholeSeconds
            val wait = when {
                seconds == null -> DEFAULT_WAIT
                seconds > MILLISECOND_THRESHOLD_SECONDS -> (seconds / 1_000).seconds
                else -> seconds.seconds
            }
            return Duration.ofSeconds(wait.coerceIn(MIN_WAIT, MAX_WAIT).inWholeSeconds)
        }
    }
}
