package gg.aquatic.bot.http

import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.health.HealthProbe
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

class HealthRoutesTest {
    private fun failingGateway() = HealthCheck(mapOf("gateway" to HealthProbe { false }, "database" to HealthProbe { true }))

    @Test
    fun `ready answers 503 naming only the failing probe`() = testApplication {
        application { routing { with(HealthRoutes(failingGateway())) { install() } } }

        val response = client.get("/health/ready")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("not ready: gateway", response.bodyAsText())
    }

    @Test
    fun `ready answers 200 when every probe passes`() = testApplication {
        val healthy = HealthCheck(mapOf("gateway" to HealthProbe { true }))
        application { routing { with(HealthRoutes(healthy)) { install() } } }

        assertEquals(HttpStatusCode.OK, client.get("/health/ready").status)
    }

    @Test
    fun `live answers 200 while a probe fails`() = testApplication {
        application { routing { with(HealthRoutes(failingGateway())) { install() } } }

        assertEquals(HttpStatusCode.OK, client.get("/health/live").status)
    }
}
