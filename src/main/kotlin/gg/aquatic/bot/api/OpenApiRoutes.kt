package gg.aquatic.bot.api

import gg.aquatic.bot.api.read.ETags
import gg.aquatic.bot.http.HttpRoutes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** Serves the OpenAPI document bundled in the jar. A missing document fails at construction, not on the first request. */
class OpenApiRoutes(private val guard: ApiRateGuard) : HttpRoutes {
    private val body: ByteArray = checkNotNull(OpenApiRoutes::class.java.getResourceAsStream(RESOURCE)) {
        "The bundled $RESOURCE is missing"
    }.use { it.readBytes() }
    private val etag = ETags.strong(body)

    override fun Route.install() {
        get(ApiEndpoint.OPENAPI.path) {
            if (!guard.admit(call)) return@get
            call.response.header(HttpHeaders.ETag, etag)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=3600")
            if (ETags.matches(call.request.headers[HttpHeaders.IfNoneMatch], etag)) {
                call.respond(HttpStatusCode.NotModified)
            } else {
                call.respondBytes(body, ContentType.Application.Json)
            }
        }
    }

    private companion object {
        const val RESOURCE = "/api/openapi.json"
    }
}
