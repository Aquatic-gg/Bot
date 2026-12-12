package gg.aquatic.bot.http

import io.ktor.server.routing.Route

/** Seam for HTTP endpoints: every implementation handed to [HttpServer] installs its routes at startup. */
fun interface HttpRoutes {
    fun Route.install()
}
