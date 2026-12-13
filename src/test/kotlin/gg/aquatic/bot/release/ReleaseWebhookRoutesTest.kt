package gg.aquatic.bot.release

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import gg.aquatic.bot.testkit.MutableClock
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseWebhookRoutesTest {
    private val secret = "test-webhook-secret-not-real-0123456789"
    private val clock = MutableClock()
    private val claims = InMemoryReleaseClaims()
    private val enqueued = CopyOnWriteArrayList<ReleaseClaim>()
    private var registry: List<Product> = listOf(product(1, "Crates").copy(githubRepo = "aquatic-gg/crates", pingRoleId = 900L))

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.WRITE_PER_CLIENT) {
        val routes = ReleaseWebhookRoutes(
            secret,
            { registry },
            claims,
            { enqueued += it; true },
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = 1000),
            clock,
        )
        application { routing { with(routes) { install() } } }
    }

    private suspend fun ApplicationTestBuilder.deliver(
        body: String = ReleasePayloads.release(),
        event: String = "release",
        delivery: String = "d-1",
        signature: String? = GitHubSignature.sign(secret, body.toByteArray()),
    ): HttpResponse = client.post(ReleaseWebhookRoutes.PATH) {
        signature?.let { header(GitHubSignature.HEADER, it) }
        header("X-GitHub-Event", event)
        header("X-GitHub-Delivery", delivery)
        setBody(body.toByteArray())
    }

    @Test
    fun `a signed published release is claimed and queued with 202`() = testApplication {
        serve()

        val response = deliver()

        assertEquals(HttpStatusCode.Accepted, response.status)
        val claim = enqueued.single()
        assertEquals(1L, claim.productId)
        assertEquals("v1.2.0", claim.tag)
        assertEquals("d-1", claim.deliveryId)
        assertEquals("Crates v1.2.0 - Spring update", claim.title)
        assertEquals("- faster opening\n- fixed a bug".replace("@", "@​"), claim.body)
        assertNotNull(claims.find(1L, "v1.2.0"))
    }

    @Test
    fun `a prerelease promoted to a full release is announced once, even next to the published delivery`() = testApplication {
        serve()

        val released = deliver(ReleasePayloads.release(action = "released"))
        val repeat = deliver(ReleasePayloads.release(action = "published"), delivery = "d-2")

        assertEquals(HttpStatusCode.Accepted, released.status)
        assertEquals(HttpStatusCode.OK, repeat.status)
        assertEquals("v1.2.0", enqueued.single().tag)
    }

    @Test
    fun `a wrong or missing signature is 401 and changes nothing`() = testApplication {
        serve()
        val body = ReleasePayloads.release()

        val wrong = deliver(body, signature = GitHubSignature.sign("another secret entirely 0123456789ab", body.toByteArray()))
        val missing = deliver(body, signature = null)
        val tampered = deliver(body, signature = GitHubSignature.sign(secret, "other".toByteArray()))

        listOf(wrong, missing, tampered).forEach { assertEquals(HttpStatusCode.Unauthorized, it.status) }
        assertTrue(enqueued.isEmpty())
        assertNull(claims.find(1L, "v1.2.0"))
    }

    @Test
    fun `an unsigned body is refused before it is parsed`() = testApplication {
        serve()

        val response = deliver("not json at all", signature = null)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `a body over 256 KiB is 413 and is not parsed`() = testApplication {
        serve()
        val body = ReleasePayloads.release(body = "x".repeat(300 * 1024))

        val response = deliver(body)

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertTrue(enqueued.isEmpty())
    }

    @Test
    fun `a signed payload that is not a release is 400`() = testApplication {
        serve()

        val response = deliver("""{"action":"published"}""")

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `ping and other events, drafts, prereleases and other actions are acknowledged and not announced`() = testApplication {
        serve()

        val responses = listOf(
            deliver(event = "ping"),
            deliver(event = "push"),
            deliver(ReleasePayloads.release(draft = true)),
            deliver(ReleasePayloads.release(prerelease = true)),
            deliver(ReleasePayloads.release(action = "edited")),
            deliver(ReleasePayloads.release(action = "created")),
        )

        responses.forEach { assertEquals(HttpStatusCode.NoContent, it.status) }
        assertTrue(enqueued.isEmpty())
        assertNull(claims.find(1L, "v1.2.0"))
    }

    @Test
    fun `a repository no active product maps to is acknowledged and not announced`() = testApplication {
        registry = listOf(
            product(1, "Crates").copy(githubRepo = "aquatic-gg/crates", status = ProductStatus.ARCHIVED),
            product(2, "Other").copy(githubRepo = "someone/else"),
        )
        serve()

        val response = deliver()

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertTrue(enqueued.isEmpty())
    }

    @Test
    fun `the repository is matched without regard to case`() = testApplication {
        serve()

        val response = deliver(ReleasePayloads.release(repo = "AQUATIC-GG/CRATES"))

        assertEquals(HttpStatusCode.Accepted, response.status)
    }

    @Test
    fun `a redelivery or a replay of the same release is 200 and queues nothing more`() = testApplication {
        serve()

        val first = deliver(delivery = "d-1")
        val redelivered = deliver(delivery = "d-1")
        val sameTagOtherDelivery = deliver(delivery = "d-2")

        assertEquals(HttpStatusCode.Accepted, first.status)
        assertEquals(HttpStatusCode.OK, redelivered.status)
        assertEquals(HttpStatusCode.OK, sameTagOtherDelivery.status)
        assertEquals(1, enqueued.size)
    }

    @Test
    fun `concurrent deliveries of one release queue it once`() = testApplication {
        serve()

        val statuses = coroutineScope {
            (1..10).map { n -> async { deliver(delivery = "d-$n").status } }.awaitAll()
        }

        assertEquals(1, statuses.count { it == HttpStatusCode.Accepted })
        assertEquals(9, statuses.count { it == HttpStatusCode.OK })
        assertEquals(1, enqueued.size)
    }

    @Test
    fun `a new tag of the same product is announced again`() = testApplication {
        serve()

        deliver(ReleasePayloads.release(tag = "v1.2.0"))
        val next = deliver(ReleasePayloads.release(tag = "v1.3.0", url = "https://github.com/Aquatic-GG/Crates/releases/tag/v1.3.0"))

        assertEquals(HttpStatusCode.Accepted, next.status)
        assertEquals(listOf("v1.2.0", "v1.3.0"), enqueued.map { it.tag })
    }

    @Test
    fun `callers over the rate limit get 429 before the body is looked at`() = testApplication {
        serve(perClient = 2)

        deliver(signature = null)
        deliver(signature = null)
        val limited = deliver(signature = null)

        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
    }
}
