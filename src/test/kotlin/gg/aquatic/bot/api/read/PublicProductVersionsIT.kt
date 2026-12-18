package gg.aquatic.bot.api.read

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.marketplace.version.MarketplaceVersionViews
import gg.aquatic.bot.marketplace.version.MemoryVersionRecords
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** The public product route end to end with a versions store that cannot be read. */
@Tag("integration")
class PublicProductVersionsIT {
    private val fixture = ExpiryFixture()
    private val clock = MutableClock()

    @Test
    fun `a versions store that throws still answers 200 with an empty marketplaceVersions`() = testApplication {
        fixture.product()
        fixture.voxelListing(42)
        val broken = MemoryVersionRecords().apply { failing = true }
        val catalog = ProductCatalog(fixture.database, MarketplaceVersionViews(broken, Duration.ofMinutes(45), clock))
        val cache = CatalogCache(clock) { catalog.publicProducts() }
        val routes = PublicProductRoutes(cache, ApiRateGuard(clock, trustProxy = false, perClient = 10, total = 10))
        application { routing { with(routes) { install() } } }

        val response = client.get("${ApiEndpoint.LIST_PRODUCTS.path}/crates")

        assertEquals(HttpStatusCode.OK, response.status)
        val product = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals(0, product.getValue("marketplaceVersions").jsonArray.size)
        assertEquals(1, product.getValue("listings").jsonArray.size)
    }
}
