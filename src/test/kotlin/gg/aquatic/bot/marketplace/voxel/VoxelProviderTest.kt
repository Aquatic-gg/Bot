package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.config.MarketplaceEnvConfig
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.verify.VerifyCustomId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoxelProviderTest {
    private val market = Marketplace.POLYMART
    private val listing = ListingRef(3, "38")
    private val nonce = "a".repeat(32)
    private val url = "https://voxel.shop/account/verify-token?service=gg.aquatic.Discord&nonce=$nonce&redirect=&tok=Ab.9_~-x"

    @Test
    fun `only supported listing paths map to the same payment resource`() {
        for (path in listOf("voxel.shop/product/38/slug", "voxel.shop/resource/example.38", "polymart.org/product/38/slug")) {
            assertIs<Validation.Valid<*>>(ProductRules.listingUrl(market, "https://$path"))
            assertEquals(38L, ProductRules.voxelResource("https://$path"))
        }
        for (path in listOf("voxel.shop.evil/product/38", "voxel.shop/product/0", "evil@voxel.shop/product/38", "voxel.shop/product/1/../38")) {
            assertIs<Validation.Invalid>(ProductRules.listingUrl(market, "https://$path"))
            assertNull(ProductRules.voxelResource("https://$path"))
        }
    }

    @Test
    fun `optional configuration never prints the key`() {
        val problems = mutableListOf<String>()
        assertNull(MarketplaceEnvConfig.load(emptyMap(), problems).voxelApiKey)
        val enabled = MarketplaceEnvConfig.load(mapOf("VOXEL_API_KEY" to "synthetic"), problems)
        assertEquals("synthetic", enabled.voxelApiKey)
        assertFalse("synthetic" in enabled.toString())
        assertTrue(problems.isEmpty())
        assertNull(MarketplaceEnvConfig.load(mapOf("VOXEL_API_KEY" to "bad key"), problems).voxelApiKey)
        assertEquals(listOf("Check VOXEL_API_KEY"), problems)
    }

    @Test
    fun `bound requests expire and cannot survive replay replacement or erasure`() {
        val operations = MemberOperations()
        val pending = operations.voxel
        val now = Instant.EPOCH
        fun issue() = assertNotNull(pending.issue(1, 2, now, listing))
        val first = issue()
        assertEquals(VerifyCustomId.Action.Voxel(first), VerifyCustomId.parse(VerifyCustomId.voxel(first)))
        assertNull(pending.consume(first, 1, 3, now))
        assertNull(pending.consume(first, 3, 2, now))
        assertEquals(listing, pending.consume(first, 1, 2, now))
        assertNull(pending.consume(first, 1, 2, now))
        assertNull(pending.consume(issue(), 1, 2, now.plusSeconds(300)))
        val old = issue()
        val current = issue()
        assertNull(pending.consume(old, 1, 2, now))
        assertNotNull(operations.beginErasure(2)).use { assertNull(operations.enter(2)) }
        assertNull(pending.consume(current, 1, 2, now))
    }

    @Test
    fun `verified buyer and exact resource give same key as manual with no public id grants`() = runTest {
        var link = url
        var valid = "true"
        var resource = "38"
        var user = "7"
        var status = HttpStatusCode.OK
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            val form = (request.body as FormDataContent).formData
            assertEquals("0", form["stringify"])
            val data = when (request.url.toString()) {
                "https://api.voxel.shop/v1/generateUserVerifyURL/" -> {
                    assertEquals(nonce, form["nonce"])
                    assertNull(form["redirect"])
                    assertNull(form["api_key"])
                    """"result":{"url":"$link"}"""
                }
                "https://api.voxel.shop/v1/verifyUser/" -> {
                    assertEquals(nonce, form["nonce"])
                    assertEquals("gg.aquatic.Discord", form["service"])
                    assertEquals("proof", form["token"])
                    """"result":{"user":{"id":7}}"""
                }
                "https://api.voxel.shop/v1/getResourceUserData/" -> {
                    assertEquals("sample", form["api_key"])
                    assertEquals("7", form["user_id"])
                    assertEquals("38", form["resource_id"])
                    """"resource":{"id":"$resource","purchaseValid":$valid,"purchaseStatus":"Confirmed"},"user":{"id":$user}"""
                }
                else -> error("Unexpected endpoint")
            }
            respond("""{"response":{"success":true,$data}}""", status)
        }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val provider = VoxelProvider(client)
            val listings = listOf(listing)
            assertEquals(ProviderResult.InvalidClaim, provider.lookup(PurchaseClaim("7"), listings))
            assertTrue(engine.requestHistory.isEmpty())
            assertEquals(url, provider.authorize(nonce))
            for (unexpected in listOf(
                url.substringBefore("&tok="), url.substringBefore("tok=") + "tok=", url + "&tok=x", url + "&extra=x",
                url + "#fragment", url + "%2f", url + "a".repeat(1024), url.replace(nonce, "other"),
                url.replace("https:", "http:"), url.replace("voxel.shop", "a@voxel.shop"),
                url.replace("voxel.shop", "voxel.shop.example"), url.replace("verify-token", "other"),
                url.replace("Discord", "Unknown"), url.replace("redirect=", "redirect=https://example.org"),
            )) {
                link = unexpected
                assertNull(provider.authorize(nonce))
            }
            val payment = PaymentRef(market, "38-7")
            assertEquals(payment, provider.manualPayment("7", listing))
            assertNull(provider.manualPayment("07", listing))
            val result = provider.verified(nonce, "proof", listings)
            assertTrue(result is ProviderResult.Ok)
            assertEquals(payment, result.value.single().payment)
            assertIs<ProviderResult.Failed>(provider.verified(nonce, "proof", listings + listing))
            val tracked = listOf(TrackedPurchase(1, payment, "7", 3, 4, null))
            assertEquals(ProviderResult.Ok(mapOf(payment to PurchaseState.Active(null))), provider.refresh(tracked))
            user = "8"
            assertIs<ProviderResult.Failed>(provider.verified(nonce, "proof", listings))
            user = "7"
            resource = "39"
            assertIs<ProviderResult.Failed>(provider.refresh(tracked))
            resource = "38"
            valid = "false"
            assertIs<ProviderResult.Failed>(provider.refresh(tracked))
            valid = "true"
            status = HttpStatusCode.ServiceUnavailable
            assertFalse(assertIs<ProviderResult.Failed>(provider.verified(nonce, "proof", listings)).unreadable)
            assertFalse(assertIs<ProviderResult.Failed>(provider.refresh(tracked)).unreadable)
            status = HttpStatusCode.TooManyRequests
            assertIs<ProviderResult.RateLimited>(provider.verified(nonce, "proof", listings))
            assertIs<ProviderResult.RateLimited>(provider.refresh(tracked))
        }
    }

    @Test
    fun `HTTP date pauses verification and polling for the full ten minutes`() = runTest {
        val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))
        var retry = "Thu, 01 Jan 2026 00:10:00 GMT"
        val engine = MockEngine { respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", retry)) }
        VoxelClient("sample", HttpClient(engine), clock).use { client ->
            val provider = VoxelProvider(client)
            val tracked = listOf(TrackedPurchase(1, PaymentRef(market, "38-7"), "7", 3, 4, null))
            assertEquals(ProviderResult.RateLimited(Duration.ofMinutes(10)), provider.refresh(tracked))
            clock.advance(Duration.ofMinutes(9))
            assertNull(provider.authorize(nonce))
            val remaining = ProviderResult.RateLimited(Duration.ofMinutes(1))
            assertEquals(remaining, provider.verified(nonce, "proof", listOf(listing)))
            assertEquals(remaining, provider.refresh(tracked))
            assertEquals(1, engine.requestHistory.size)
            clock.advance(Duration.ofMinutes(1))
            retry = "Sat, 03 Jan 2026 00:00:00 GMT"
            assertEquals(ProviderResult.RateLimited(Duration.ofDays(1)), provider.verified(nonce, "proof", listOf(listing)))
            assertEquals(2, engine.requestHistory.size)
        }
    }

    @Test
    fun `throttling blocks other members and polling until the longest bounded deadline`() = runTest {
        val clock = MutableClock()
        var wait = "90"
        val engine = MockEngine {
            if (wait.isNotEmpty()) respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", wait))
            else respond("""{"response":{"success":true,"result":{"url":"$url"}}}""")
        }
        VoxelClient("sample", HttpClient(engine), clock).use { client ->
            val provider = VoxelProvider(client)
            val payment = PaymentRef(market, "38-7")
            val tracked = listOf(TrackedPurchase(1, payment, "7", 3, 4, null))
            assertNull(provider.authorize(nonce))
            clock.advance(Duration.ofSeconds(30))
            assertNull(provider.authorize("b".repeat(32)))
            val remaining = ProviderResult.RateLimited(Duration.ofSeconds(60))
            assertEquals(remaining, provider.verified("c".repeat(32), "proof", listOf(listing)))
            assertEquals(remaining, provider.refresh(tracked))
            assertEquals(1, engine.requestHistory.size)
            clock.advance(Duration.ofSeconds(60))
            wait = "9999999"
            assertEquals(ProviderResult.RateLimited(Duration.ofDays(1)), provider.refresh(tracked))
            assertNull(provider.authorize(nonce))
            assertEquals(2, engine.requestHistory.size)
            clock.advance(Duration.ofDays(1))
            wait = ""
            assertEquals(url, provider.authorize(nonce))
            assertEquals(3, engine.requestHistory.size)
        }
    }

    @Test
    fun `ambiguous status or multiple resources never grant a license`() = runTest {
        var status = ""
        val engine = MockEngine { request ->
            val resource = (request.body as FormDataContent).formData["resource_id"]
            val fields = when (resource) {
                null -> """"result":{"user":{"id":7}}"""
                "38" -> """"resource":{"id":"38","purchaseValid":true,"purchaseStatus":"Confirmed"},"user":{"id":7}"""
                else -> """"resource":{"id":"39","purchaseValid":false$status},"user":{"id":7}"""
            }
            respond("""{"response":{"success":true,$fields}}""")
        }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val provider = VoxelProvider(client)
            assertIs<ProviderResult.Failed>(provider.verified(nonce, "proof", listOf(listing, ListingRef(4, "39"))))
            assertIs<ProviderResult.Failed>(provider.verified(nonce, "proof", emptyList()))
            assertTrue(engine.requestHistory.isEmpty())
            for (raw in listOf("", "null", "3", "{}", "\"Unknown\"")) {
                status = if (raw.isEmpty()) "" else ""","purchaseStatus":$raw"""
                val result = provider.verified(nonce, "proof", listOf(ListingRef(4, "39")))
                assertIs<ProviderResult.Failed>(result)
            }
        }
    }
}
