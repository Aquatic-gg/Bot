package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoxelClientLatestUpdateTest {
    private fun body(resource: String = "38", version: String = "\"2.1.0\"", time: String = "1780000000") =
        """{"response":{"success":true,"resource":{"id":"$resource","url":"https://voxel.shop/r/$resource","updates":{"latest":{"id":"9","version":$version,"time":$time}}}}}"""

    private fun client(engine: MockEngine, clock: MutableClock = MutableClock()) = VoxelClient("secret-key-not-real", HttpClient(engine), clock)

    @Test
    fun `the latest update is read for exactly the asked resource`() = runTest {
        val engine = MockEngine { respond(body()) }

        client(engine).use { assertEquals(ProviderResult.Ok(VoxelUpdate("2.1.0", 1780000000L)), it.latestUpdate("38")) }

        val request = engine.requestHistory.single()
        assertTrue(request.url.toString().endsWith("/v1/getResourceInfo/"))
        assertEquals("38", (request.body as FormDataContent).formData["resource_id"])
    }

    @Test
    fun `no api key is sent with the latest update request`() = runTest {
        val engine = MockEngine { respond(body()) }

        client(engine).use { it.latestUpdate("38") }

        val request = engine.requestHistory.single()
        assertNull((request.body as FormDataContent).formData["api_key"])
        assertTrue("secret-key-not-real" !in request.url.toString())
    }

    @Test
    fun `a time sent as a string is read`() = runTest {
        val engine = MockEngine { respond(body(time = "\"1780000000\"")) }

        client(engine).use { assertEquals(ProviderResult.Ok(VoxelUpdate("2.1.0", 1780000000L)), it.latestUpdate("38")) }
    }

    @Test
    fun `a numeric version is read`() = runTest {
        val engine = MockEngine { respond(body(version = "3")) }

        client(engine).use { assertEquals(ProviderResult.Ok(VoxelUpdate("3", 1780000000L)), it.latestUpdate("38")) }
    }

    @Test
    fun `an answer about another resource is never a version of this one`() = runTest {
        val engine = MockEngine { respond(body(resource = "39")) }

        client(engine).use { assertEquals(true, assertIs<ProviderResult.Failed>(it.latestUpdate("38")).unreadable) }
    }

    @Test
    fun `a failed envelope fails`() = runTest { assertFails("""{"response":{"success":false}}""") }

    @Test
    fun `a missing update fails`() = runTest {
        assertFails("""{"response":{"success":true,"resource":{"id":"38","updates":{}}}}""")
        assertFails("""{"response":{"success":true,"resource":{"id":"38","updates":{"latest":{"time":1}}}}}""")
    }

    @Test
    fun `malformed json fails`() = runTest { assertFails("{broken") }

    private suspend fun assertFails(answer: String) {
        val engine = MockEngine { respond(answer) }
        client(engine).use { assertIs<ProviderResult.Failed>(it.latestUpdate("38"), answer) }
    }

    @Test
    fun `a body over 64 KiB fails`() = runTest {
        val engine = MockEngine { respond(body(version = "\"${"1".repeat(70_000)}\"")) }

        client(engine).use { assertIs<ProviderResult.Failed>(it.latestUpdate("38")) }
    }

    @Test
    fun `a 429 pauses the shared deadline so the next call sends nothing`() = runTest {
        val clock = MutableClock()
        val engine = MockEngine { respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "30")) }

        client(engine, clock).use {
            assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(30)), it.latestUpdate("38"))
            assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(30)), it.purchased("7", "38"))
        }
        assertEquals(1, engine.requestHistory.size)
    }
}
