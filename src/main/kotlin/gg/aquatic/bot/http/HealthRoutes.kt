package gg.aquatic.bot.http

import gg.aquatic.bot.health.HealthCheck
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * `/health/live` answers while the process runs and depends on nothing, so a gateway or database outage
 * never gets the container restarted. `/health/ready` reports the probes and exposes only their names.
 */
class HealthRoutes(private val healthCheck: HealthCheck) : HttpRoutes {
    override fun Route.install() {
        get("/health/live") {
            call.respondText("ok")
        }
        get("/health/ready") {
            val report = healthCheck.report()
            if (report.ready) {
                call.respondText("ready")
            } else {
                call.respondText("not ready: ${report.failing.joinToString()}", status = HttpStatusCode.ServiceUnavailable)
            }
        }
    }
}
