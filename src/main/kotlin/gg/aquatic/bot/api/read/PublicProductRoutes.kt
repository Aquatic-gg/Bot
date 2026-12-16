package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.http.HttpRoutes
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
import org.slf4j.LoggerFactory

/**
 * The public, read-only product catalog. Active products only: an archived slug answers exactly like an unknown one,
 * so the API does not reveal that it ever existed. Responses carry a strong ETag and may be served stale on error.
 */
class PublicProductRoutes(
    private val cache: CatalogCache,
    private val guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(PublicProductRoutes::class.java)

    override fun Route.install() {
        get(ApiEndpoint.LIST_PRODUCTS.path) { serve(call) { it.list } }
        get(ApiEndpoint.GET_PRODUCT.path) {
            val slug = call.pathParameters["slug"]
            serve(call) { rendered -> slug?.let(rendered.bySlug::get) }
        }
    }

    private suspend fun serve(call: ApplicationCall, pick: (CatalogCache.Rendered) -> CatalogCache.Entry?) {
        if (!guard.admit(call)) return
        val rendered = try {
            cache.get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("The public product catalog could not be loaded", e)
            ApiError.INTERNAL.respond(call)
            return
        }
        val entry = pick(rendered) ?: return ApiError.NOT_FOUND.respond(call)
        call.response.header(HttpHeaders.ETag, entry.etag)
        call.response.header(HttpHeaders.CacheControl, CACHE_CONTROL)
        if (ETags.matches(call.request.headers[HttpHeaders.IfNoneMatch], entry.etag)) {
            call.respond(HttpStatusCode.NotModified)
        } else {
            call.respondBytes(entry.body, ContentType.Application.Json)
        }
    }

    private companion object {
        const val CACHE_CONTROL = "public, max-age=60, stale-if-error=86400"
    }
}
