package gg.aquatic.bot.http

import gg.aquatic.bot.app.Service
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing

class HttpServer(
    private val host: String,
    private val port: Int,
    private val routes: List<HttpRoutes>,
) : Service {
    override val name: String = "http"

    private var server: EmbeddedServer<*, *>? = null

    override suspend fun start() {
        val created = embeddedServer(CIO, port = port, host = host) {
            routing {
                routes.forEach { with(it) { install() } }
            }
        }
        server = created
        created.startSuspend(wait = false)
    }

    override suspend fun stop() {
        server?.stopSuspend(GRACE_MILLIS, TIMEOUT_MILLIS)
        server = null
    }

    private companion object {
        const val GRACE_MILLIS = 300L
        const val TIMEOUT_MILLIS = 1500L
    }
}
