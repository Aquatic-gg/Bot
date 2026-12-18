package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.config.MarketplaceConfig
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.reviews.ReviewText
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher
import gg.aquatic.bot.stats.source.JsonFields
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * The BuiltByBit creator API, reached only through [fetcher]. An answer is complete or it is not an answer: a failed
 * request, a rate limit, a malformed body or a list of more than [MAX_PAGES] pages is never an empty list, because the
 * poller reads a purchase missing from an answer as a refund.
 *
 * The creator API takes each filter as one comma-separated value. Array-style parameters can silently return
 * unrelated rows, so every response must also match the filters.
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
        // Licenses have no stable ID. Different start dates can produce the same projected license.
        val seen = HashSet<JsonElement>()
        return list("licenses", "license", query) { row ->
            BuiltByBitLicenses.read(row)?.takeIf { it.contentId in resourceIds && it.buyerId in buyerIds && seen.add(row) }
        }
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
        val query = listOf(ids("resource_ids", resourceIds), ids("buyer_ids", buyerIds), ids("external_tids", externalTids)).joinToString("&")
        val seen = HashSet<Long>()
        return list("purchases", "purchase", query) { row ->
            BuiltByBitPurchase.read(row)?.takeIf {
                it.contentId in resourceIds && it.buyerId in buyerIds && it.externalTid in externalTids && seen.add(it.purchaseId)
            }
        }
    }

    /** Every review of [resourceId], all pages. */
    suspend fun reviews(resourceId: Long): ProviderResult<List<BuiltByBitReview>> {
        if (resourceId < 1) return ProviderResult.Failed("invalid id")
        val seen = HashSet<Long>()
        return list("reviews", "review", ids("resource_ids", listOf(resourceId))) { row ->
            BuiltByBitReview.read(row)?.takeIf { it.resourceId == resourceId && seen.add(it.reviewId) }
        }
    }

    /**
     * Whether the token sees [resourceId]: one license of it, asked without a buyer filter, one row of one page. The only
     * query that asks for everyone, bounded to a single row. The buyer of that row (the canary) when it is a license of
     * [resourceId]; an empty list and a row of another resource give null, because BuiltByBit answers 200 with an empty list
     * for a resource the token cannot see exactly as for one nobody bought, so an empty answer proves nothing.
     *
     * Live, read-only token, 2026-12-17: `licenses?resource_ids=R&per_page=1` gave `stats.total` = the true license count of R
     * for all 18 resources of an account of 526 licenses, with a row whose `content_id` was R; an unknown or foreign
     * resource gave 200 with an empty list. The stats of this query legitimately exceed [MAX_PAGES] pages, so the caps of
     * [list] do not apply, while the counts must still be exact and agree with each other.
     */
    suspend fun probe(resourceId: Long): ProviderResult<Long?> {
        if (resourceId < 1) return ProviderResult.Failed("invalid id")
        val query = ids("resource_ids", listOf(resourceId))
        return when (val result = page("licenses", "license", query, 1, BuiltByBitLicenses::read, perPage = 1, probe = true)) {
            is ProviderResult.Ok -> ProviderResult.Ok(result.value.rows.firstOrNull { it.contentId == resourceId }?.buyerId)
            is ProviderResult.RateLimited -> ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> result
            ProviderResult.InvalidClaim -> ProviderResult.InvalidClaim
        }
    }

    private suspend fun <T : Any> list(
        endpoint: String,
        noun: String,
        query: String,
        reader: (JsonElement) -> T?,
    ): ProviderResult<List<T>> {
        val all = ArrayList<T>()
        var page = 1
        var first: Page<T>? = null
        while (true) {
            val answer = when (val result = page(endpoint, noun, query, page, reader)) {
                is ProviderResult.Ok -> result.value
                is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
                is ProviderResult.Failed -> return result
                ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
            }
            val expected = first
            if (expected == null) {
                first = answer
            } else if (answer.maxPage != expected.maxPage || answer.total != expected.total || answer.perPage != expected.perPage) {
                return ProviderResult.Failed("inconsistent pagination", unreadable = true)
            }
            all += answer.rows
            if (page >= answer.maxPage) return ProviderResult.Ok(all)
            page++
        }
    }

    private suspend fun <T : Any> page(
        endpoint: String,
        noun: String,
        query: String,
        page: Int,
        reader: (JsonElement) -> T?,
        perPage: Int = PER_PAGE,
        probe: Boolean = false,
    ): ProviderResult<Page<T>> {
        val body = when (val result = get("$BASE/$endpoint?$query&page=$page&per_page=$perPage")) {
            is ProviderResult.Ok -> result.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> return result
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        return parse(body, endpoint, noun, page, reader, perPage, probe)
    }

    /**
     * The display name of member [memberId], or Ok(null) when the answer has none that fits 1 to 64 characters without controls.
     *
     * NOT_VERIFIED (no token, no live call): `GET /v1/members/{id}` with `data.username`; any other shape reads as no name.
     */
    suspend fun memberName(memberId: Long): ProviderResult<String?> {
        if (memberId < 1) return ProviderResult.Failed("invalid id")
        val body = when (val result = get("$MEMBERS/$memberId")) {
            is ProviderResult.Ok -> result.value
            is ProviderResult.RateLimited -> return ProviderResult.RateLimited(result.wait)
            is ProviderResult.Failed -> return result
            ProviderResult.InvalidClaim -> return ProviderResult.InvalidClaim
        }
        val root = JsonFields.parse(body) as? JsonObject ?: return ProviderResult.Failed("malformed body")
        if (root["result"] == JsonPrimitive("error")) {
            val code = JsonFields.member(root, "error", "code")
            return if (RATE_LIMIT_CODES.any { code == JsonPrimitive(it) }) ProviderResult.RateLimited(clampRetry(null)) else ProviderResult.Failed("api error")
        }
        if (root["result"] != JsonPrimitive("success")) return ProviderResult.Failed("malformed body")
        val name = (JsonFields.member(root, "data", "username") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return ProviderResult.Ok(name?.let(ReviewText::author))
    }

    private suspend fun get(url: String): ProviderResult<ByteArray> {
        val request = FetchRequest(url, HOSTS, headers = mapOf("Authorization" to authorization))
        return when (val result = fetcher.fetch(request)) {
            is FetchResult.Ok -> ProviderResult.Ok(result.body)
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

    private fun <T : Any> parse(
        body: ByteArray,
        endpoint: String,
        noun: String,
        page: Int,
        reader: (JsonElement) -> T?,
        asked: Int,
        probe: Boolean,
    ): ProviderResult<Page<T>> {
        val root = JsonFields.parse(body) as? JsonObject ?: return ProviderResult.Failed("malformed body")
        if (root["result"] == JsonPrimitive("error")) {
            val code = JsonFields.member(root, "error", "code")
            val limited = RATE_LIMIT_CODES.any { code == JsonPrimitive(it) }
            return if (limited) ProviderResult.RateLimited(clampRetry(null)) else ProviderResult.Failed("api error")
        }
        if (root["result"] != JsonPrimitive("success")) return ProviderResult.Failed("malformed body")
        val rows = JsonFields.array(JsonFields.member(root, "data", endpoint)) ?: return ProviderResult.Failed("malformed body")
        val invalid = ProviderResult.Failed("inconsistent pagination", unreadable = true)
        val stats = JsonFields.member(root, "data", "stats") as? JsonObject ?: return invalid
        val maxPage = count(stats["max_page"]) ?: return invalid
        if (!probe && maxPage > MAX_PAGES) return ProviderResult.Failed("too many pages", unreadable = true)
        val perPage = count(stats["per_page"])?.takeIf { if (probe) it == asked else it in 1..PER_PAGE } ?: return invalid
        val total = count(stats["total"])?.takeIf { probe || it <= MAX_PAGES * perPage } ?: return invalid
        if (count(stats["page"]) != page || page > maxPage.coerceAtLeast(1)) return invalid
        if (maxPage != (total + perPage - 1) / perPage || rows.size != minOf(perPage, total - (page - 1) * perPage)) return invalid
        val read = rows.map { reader(it) ?: return ProviderResult.Failed("malformed $noun", unreadable = true) }
        return ProviderResult.Ok(Page(read, maxPage, total, perPage))
    }

    private fun count(value: JsonElement?): Int? =
        (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.takeIf { COUNT.matches(it) }?.toIntOrNull()

    private fun <T : Comparable<T>> ids(name: String, values: Collection<T>) =
        values.distinct().sorted().joinToString(",", prefix = "$name=")

    override fun toString() = "BuiltByBitClient"

    private class Page<T>(val rows: List<T>, val maxPage: Int, val total: Int, val perPage: Int)

    companion object {
        const val MAX_PAGES = 20

        const val HOST = "api.builtbybit.com"
        private const val BASE = "https://$HOST/v2/resources/creator"
        private const val MEMBERS = "https://$HOST/v1/members"
        private const val PER_PAGE = 100
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val MILLISECOND_THRESHOLD_SECONDS = 3_600L
        private val RATE_LIMIT_CODES = setOf("rate_limited", "RateLimitExceededError")
        private val HOSTS = setOf(HOST)
        private val TRANSACTION = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val COUNT = Regex("0|[1-9][0-9]{0,9}")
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

        /** How long to pause after a 429 or an error body with a rate limit code: what the fetcher measured, or a minute when it measured nothing, within 1 second and 15 minutes. */
        fun clampRetry(asked: KotlinDuration?): Duration =
            Duration.ofSeconds((asked ?: DEFAULT_WAIT).coerceIn(MIN_WAIT, MAX_WAIT).inWholeSeconds)
    }
}
