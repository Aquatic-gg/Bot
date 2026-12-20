package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.reviews.store.ReviewStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * The public, read-only reviews: visible ones only, newest first, in pages of 1 to 50 with an opaque cursor. A page is
 * answered with a strong ETag and may be cached for a minute.
 */
class PublicReviewRoutes(
    private val store: ReviewStore,
    private val guard: ApiRateGuard,
) : HttpRoutes {
    private class Invalid(val field: String) : RuntimeException(field, null, false, false)

    private val logger = LoggerFactory.getLogger(PublicReviewRoutes::class.java)

    override fun Route.install() {
        get(ApiEndpoint.LIST_REVIEWS.path) {
            serve(call) { limit, after ->
                val page = store.publicPage(limit, after)
                JsonObject(
                    linkedMapOf(
                        "reviews" to ReviewJson.reviews(page.reviews),
                        "nextCursor" to cursor(page),
                        "aggregate" to ReviewJson.aggregate(store.aggregate()),
                    ),
                )
            }
        }
    }

    /** The paging query is read and checked before [build] runs. */
    private suspend fun serve(call: ApplicationCall, build: suspend (Int, ReviewCursor?) -> JsonObject) {
        if (!guard.admit(call)) return
        val bytes = try {
            val limit = limit(call)
            val after = call.request.queryParameters[CURSOR]?.let { ReviewCursor.parse(it) ?: throw Invalid(CURSOR) }
            build(limit, after).toString().toByteArray(Charsets.UTF_8)
        } catch (invalid: Invalid) {
            return ApiError.INVALID_FIELD.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("The public reviews could not be read", failure)
            return ApiError.INTERNAL.respond(call)
        }
        val etag = ETags.strong(bytes)
        call.response.header(HttpHeaders.ETag, etag)
        call.response.header(HttpHeaders.CacheControl, CACHE_CONTROL)
        if (ETags.matches(call.request.headers[HttpHeaders.IfNoneMatch], etag)) {
            call.respond(HttpStatusCode.NotModified)
        } else {
            call.respondBytes(bytes, ContentType.Application.Json)
        }
    }

    private fun limit(call: ApplicationCall): Int {
        val raw = call.request.queryParameters[LIMIT] ?: return DEFAULT_LIMIT
        return raw.takeIf { it.length <= MAX_LIMIT_DIGITS }?.toIntOrNull()?.takeIf { it in 1..MAX_LIMIT } ?: throw Invalid(LIMIT)
    }

    private fun cursor(page: ReviewPage): JsonElement = ReviewJson.cursor(page.next?.encode())

    private companion object {
        const val LIMIT = "limit"
        const val CURSOR = "cursor"
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
        const val MAX_LIMIT_DIGITS = 3
        const val CACHE_CONTROL = "public, max-age=60"
    }
}
