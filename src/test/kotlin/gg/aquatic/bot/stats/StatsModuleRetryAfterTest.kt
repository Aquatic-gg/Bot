package gg.aquatic.bot.stats

import gg.aquatic.bot.config.StatsConfig
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.HostResolver
import gg.aquatic.bot.stats.fetch.HostThrottle
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds

class StatsModuleRetryAfterTest {
    private val host = "api.builtbybit.com"
    private val throttle = HostThrottle(minGapMillis = 0, nowMillis = { 1_000_000L })

    private fun module(rule: (String, kotlin.time.Duration) -> kotlin.time.Duration): StatsModule {
        val engine = MockEngine { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "5000")) }
        val client = HttpClient(engine) {
            followRedirects = false
            expectSuccess = false
        }
        return StatsModule(
            StatsConfig(),
            mockk<Database>(relaxed = true),
            mockk<ProductCatalog>(relaxed = true),
            "test",
            rule,
            client = client,
            resolver = HostResolver { listOf(InetAddress.getByName("1.1.1.1")) },
            throttle = throttle,
        )
    }

    @Test
    fun `the rule BotApplication passes reads the retry-after of the marketplace host through the module's fetcher`() {
        val module = module(BuiltByBitClient.Companion::retryAfterOf)

        runBlocking { module.fetcher.fetch(FetchRequest("https://$host/v1/resources", setOf(host))) }

        assertEquals(5.seconds, assertNotNull(throttle.pausedFor(host)))
    }

    @Test
    fun `a module given no reading rule pauses the host for the hour cap, which is the difference the wiring makes`() {
        val module = module { _, asked -> asked }

        runBlocking { module.fetcher.fetch(FetchRequest("https://$host/v1/resources", setOf(host))) }

        assertEquals(HostThrottle.MAX_PAUSE, assertNotNull(throttle.pausedFor(host)))
    }
}
