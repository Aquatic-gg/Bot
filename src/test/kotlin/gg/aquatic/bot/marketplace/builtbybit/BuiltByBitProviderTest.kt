package gg.aquatic.bot.marketplace.builtbybit

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class BuiltByBitProviderTest {
    private val base = "https://api.builtbybit.com/v2/resources/creator"
    private val tail = "&page=1&per_page=100"
    private val listings = listOf(ListingRef(5L, "42"), ListingRef(6L, "not-a-number"))
    private val purchasesUrl = "$base/purchases?resource_ids=42&buyer_ids=7&external_tids=TX-1$tail"
    private val licensesUrl = "$base/licenses?resource_ids=42&buyer_ids=7$tail"

    private fun provider(fetcher: FakeFetcher) = BuiltByBitProvider(BuiltByBitClient(fetcher, "test-token-not-real"))

    private fun lookup(fetcher: FakeFetcher, proof: String, account: String?) =
        runBlocking { provider(fetcher).lookup(PurchaseClaim(proof, account), listings) }

    private fun purchases(buyer: Int, tid: String?) = """{"result":"success","data":{"purchases":[{"purchase_id":900,"content_type":"resource","content_id":42,"buyer_id":$buyer,"external_tid":${tid?.let { "\"$it\"" }}}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}"""

    private val noPurchases = """{"result":"success","data":{"purchases":[],"stats":{"page":1,"per_page":100,"total":0,"max_page":0}}}"""
    private val emptyList = """{"result":"success","data":{"licenses":[],"stats":{"page":1,"per_page":100,"total":0,"max_page":0}}}"""
    private val oneLicense = """{"result":"success","data":{"licenses":[{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":true,"active":true}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}"""

    @Test
    fun `a purchase the licenses answer does not return is reported absent, one it returns keeps its state`() {
        val tracked = listOf(
            TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null),
            TrackedPurchase(2, PaymentRef(Marketplace.BUILTBYBIT, "42-8"), "8", 5L, 11L, null),
        )
        val url = "$base/licenses?resource_ids=42&buyer_ids=7,8$tail"
        val fetcher = FakeFetcher().answerJson(url, oneLicense)

        val result = runBlocking { provider(fetcher).refresh(tracked) }

        assertEquals(
            mapOf(tracked[0].payment to PurchaseState.Active(null), tracked[1].payment to PurchaseState.Absent),
            assertIs<ProviderResult.Ok<Map<PaymentRef, PurchaseState>>>(result).value,
        )
        assertEquals(listOf(url), fetcher.requests.map { it.url })
    }

    @Test
    fun `a claim with the right buyer and transaction gets the buyer's licenses for the listed products`() {
        val fetcher = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-1")).answerJson(licensesUrl, oneLicense)

        val result = assertIs<ProviderResult.Ok<List<MarketplacePurchase>>>(lookup(fetcher, "7", "TX-1"))

        assertEquals(listOf(5L), result.value.map { it.productId })
        assertEquals(listOf(PaymentRef(Marketplace.BUILTBYBIT, "42-7")), result.value.map { it.payment })
    }

    private fun claimedPurchase(vararg records: String): MarketplacePurchase {
        val rows = records.joinToString(",") { """{"content_type":"resource","content_id":42,"buyer_id":7,$it}""" }
        val body = """{"result":"success","data":{"licenses":[$rows],
            "stats":{"page":1,"per_page":100,"total":${records.size},"max_page":1}}}"""
        val fetcher = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-1")).answerJson(licensesUrl, body)
        return assertIs<ProviderResult.Ok<List<MarketplacePurchase>>>(lookup(fetcher, "7", "TX-1")).value.single()
    }

    @Test
    fun `a permanent license wins in either order when claiming one payment`() {
        val permanent = """"permanent":true,"active":true"""
        val temporary = """"permanent":false,"end_date":1900000000"""
        val purchase = claimedPurchase(temporary, permanent)

        assertEquals(PurchaseState.Active(null), purchase.state)
        assertEquals(null, purchase.expiresAt)
        assertEquals(purchase, claimedPurchase(permanent, temporary))
    }

    @Test
    fun `a claim takes the longest active temporary license regardless of inactive records`() {
        val purchase = claimedPurchase(
            """"permanent":false,"end_date":1900000000""",
            """"permanent":false,"end_date":2000000000""",
            """"permanent":true,"active":false""",
        )
        val expiry = Instant.ofEpochSecond(2000000000)
        assertEquals(PurchaseState.Active(expiry), purchase.state)
        assertEquals(expiry, purchase.expiresAt)
    }

    @Test
    fun `only inactive records produce one absent payment`() {
        val purchase = claimedPurchase(
            """"permanent":false,"active":false,"end_date":2000000000""",
            """"permanent":true,"active":false""",
        )
        assertEquals(PurchaseState.Absent, purchase.state)
        assertEquals(null, purchase.expiresAt)
    }

    @Test
    fun `a transaction that is not the buyer's, or another buyer's, proves nothing and no license is read`() {
        val none = FakeFetcher().answerJson(purchasesUrl, noPurchases)
        val otherBuyer = FakeFetcher().answerJson(purchasesUrl, purchases(8, "TX-1"))
        val otherTransaction = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-2"))

        assertEquals(ProviderResult.InvalidClaim, lookup(none, "7", "TX-1"))
        assertEquals(listOf(purchasesUrl), none.requests.map { it.url })
        for (fetcher in listOf(otherBuyer, otherTransaction)) {
            assertIs<ProviderResult.Failed>(lookup(fetcher, "7", "TX-1"))
            assertEquals(listOf(purchasesUrl), fetcher.requests.map { it.url })
        }
    }

    @Test
    fun `one matching transaction proves the buyer for all requested licenses`() {
        val fetcher = FakeFetcher()
            .answerJson("$base/purchases?resource_ids=42,43&buyer_ids=7&external_tids=TX-1$tail", purchases(7, "TX-1"))
            .answerJson("$base/licenses?resource_ids=42,43&buyer_ids=7$tail", oneLicense.replace("42", "43"))
        val result = runBlocking {
            provider(fetcher).lookup(PurchaseClaim("7", "TX-1"), listings + ListingRef(9L, "43"))
        }

        assertEquals(listOf(9L), assertIs<ProviderResult.Ok<List<MarketplacePurchase>>>(result).value.map { it.productId })
    }

    @Test
    fun `out of scope records cannot establish ownership or count as missing licenses`() {
        val tracked = listOf(TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null))
        for ((key, replacement) in listOf("resource" to "other", "42" to "43", "content_type" to "missing")) {
            val wrongProof = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-1").replace(key, replacement))
            assertIs<ProviderResult.Failed>(lookup(wrongProof, "7", "TX-1"))
            assertEquals(listOf(purchasesUrl), wrongProof.requests.map { it.url })

            val wrongLicense = FakeFetcher().answerJson(licensesUrl, oneLicense.replace(key, replacement))
            assertIs<ProviderResult.Failed>(runBlocking { provider(wrongLicense).refresh(tracked) })
        }
    }

    @Test
    fun `a cross product row inside the filters does not become a tracked payment`() {
        val tracked = listOf(
            TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-8"), "8", 5L, 10L, null),
            TrackedPurchase(2, PaymentRef(Marketplace.BUILTBYBIT, "43-7"), "7", 6L, 11L, null),
        )
        val fetcher = FakeFetcher().answerJson("$base/licenses?resource_ids=42,43&buyer_ids=7,8$tail", oneLicense)
            .answerJson(probeUrl(43), emptyProbe)
        val result = runBlocking { provider(fetcher).refresh(tracked) }

        assertEquals(
            ProviderResult.Ok(mapOf(tracked[0].payment to PurchaseState.Absent, tracked[1].payment to PurchaseState.Unknown)),
            result,
        )
    }

    private fun probeUrl(resource: Int) = "$base/licenses?resource_ids=$resource&page=1&per_page=1"

    private val emptyProbe = """{"result":"success","data":{"licenses":[],"stats":{"page":1,"per_page":1,"total":0,"max_page":0}}}"""

    private fun probeOf(resource: Int) = """{"result":"success","data":{"licenses":[{"content_type":"resource","content_id":$resource,"buyer_id":9,"permanent":true,"active":true}],"stats":{"page":1,"per_page":1,"total":526,"max_page":526}}}"""

    // The probe row's buyer is 9; the second query asks the batch buyer 7 together with that canary.
    private val canaryUrl = "$base/licenses?resource_ids=42&buyer_ids=7,9$tail"
    private val canaryAnswer = """{"result":"success","data":{"licenses":[{"content_type":"resource","content_id":42,"buyer_id":9,"permanent":true,"active":true}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}"""

    private val lone = listOf(TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null))

    private fun refresh(provider: BuiltByBitProvider, tracked: List<TrackedPurchase> = lone) = runBlocking { provider.refresh(tracked) }

    @Test
    fun `an absent purchase of a resource the token cannot be shown to see is unknown`() {
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), emptyProbe)

        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Unknown)), refresh(provider(fetcher)))
    }

    @Test
    fun `an absent purchase is absent once the probe finds a license of its resource`() {
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(canaryUrl, canaryAnswer)

        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Absent)), refresh(provider(fetcher)))
        assertEquals(listOf(licensesUrl, probeUrl(42), canaryUrl), fetcher.requests.map { it.url })
    }

    @Test
    fun `an answer wrongly empty while the probe still returns a license leaves the purchase unknown`() {
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(canaryUrl, emptyList)

        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Unknown)), refresh(provider(fetcher)))
    }

    @Test
    fun `a canary row missing while another buyer of the resource is listed leaves the purchase unknown`() {
        val other = canaryAnswer.replace("\"buyer_id\":9", "\"buyer_id\":11")
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(canaryUrl, other)

        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Unknown)), refresh(provider(fetcher)))
    }

    @Test
    fun `a buyer of the first answer missing from the second leaves the purchase unknown even when the canary is listed`() {
        val tracked = listOf(
            TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null),
            TrackedPurchase(2, PaymentRef(Marketplace.BUILTBYBIT, "43-8"), "8", 6L, 11L, null),
        )
        val firstUrl = "$base/licenses?resource_ids=42,43&buyer_ids=7,8$tail"
        val secondUrl = "$base/licenses?resource_ids=42,43&buyer_ids=7,8,9$tail"
        val fetcher = FakeFetcher().answerJson(firstUrl, oneLicense).answerJson(probeUrl(43), probeOf(43))
            .answerJson(secondUrl, canaryAnswer.replace("\"content_id\":42", "\"content_id\":43"))

        assertEquals(
            ProviderResult.Ok(mapOf(tracked[0].payment to PurchaseState.Active(null), tracked[1].payment to PurchaseState.Unknown)),
            refresh(provider(fetcher), tracked),
        )
    }

    @Test
    fun `a second answer that lists the purchase itself gives its state`() {
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(canaryUrl, oneLicense)

        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Active(null))), refresh(provider(fetcher)))
    }

    @Test
    fun `a failing or rate-limited second query keeps the purchase unknown or rate-limits the refresh`() {
        val failing = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answer(canaryUrl, FetchResult.Timeout)
        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Unknown)), refresh(provider(failing)))

        val limited = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answer(canaryUrl, FetchResult.Status(429, 5.seconds))
        assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(5)), refresh(provider(limited)))
    }

    @Test
    fun `no probe when the answer lists a license of the resource, and a proof is reused for four minutes`() {
        val listed = FakeFetcher().answerJson(licensesUrl, oneLicense)
        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Active(null))), refresh(provider(listed)))
        assertEquals(listOf(licensesUrl), listed.requests.map { it.url })

        val time = TestTimeSource()
        val fetcher = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(canaryUrl, canaryAnswer)
        val provider = BuiltByBitProvider(BuiltByBitClient(fetcher, "test-token-not-real"), time)
        refresh(provider)
        time += 3.minutes
        refresh(provider)
        assertEquals(listOf(licensesUrl, probeUrl(42), canaryUrl, licensesUrl, canaryUrl), fetcher.requests.map { it.url })
        time += 1.minutes
        refresh(provider)
        assertEquals(
            listOf(licensesUrl, probeUrl(42), canaryUrl, licensesUrl, canaryUrl, licensesUrl, probeUrl(42), canaryUrl),
            fetcher.requests.map { it.url },
        )
    }

    @Test
    fun `a failing probe leaves the purchase unknown, a rate-limited probe rate-limits the refresh`() {
        val failing = FakeFetcher().answerJson(licensesUrl, emptyList).answer(probeUrl(42), FetchResult.Timeout)
        assertEquals(ProviderResult.Ok(mapOf(lone[0].payment to PurchaseState.Unknown)), refresh(provider(failing)))

        val limited = FakeFetcher().answerJson(licensesUrl, emptyList).answer(probeUrl(42), FetchResult.Status(429, 5.seconds))
        assertEquals(ProviderResult.RateLimited(Duration.ofSeconds(5)), refresh(provider(limited)))
    }

    private fun logged(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger("gg.aquatic.bot.marketplace.BuiltByBitProvider") as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }
        return appender.list.map { it.formattedMessage }
    }

    @Test
    fun `a failed probe is logged with its resource and reason and never with the token`() {
        val failing = FakeFetcher().answerJson(licensesUrl, emptyList).answer(probeUrl(42), FetchResult.Timeout)

        val lines = logged { refresh(provider(failing)) }

        assertEquals(listOf("probe of resource 42 failed, its purchases stay unknown: timeout"), lines)
        assertTrue(lines.none { "test-token-not-real" in it })
    }

    @Test
    fun `a failed second query is logged with the count and reason, and no guard warning follows`() {
        val failing = FakeFetcher().answerJson(licensesUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answer(canaryUrl, FetchResult.Timeout)

        val lines = logged { refresh(provider(failing)) }

        assertEquals(listOf("second query failed, 1 purchases stay unknown: timeout"), lines)
        assertTrue(lines.none { "test-token-not-real" in it })
    }

    @Test
    fun `the guard warning names every affected resource and appears only for a non-empty second answer`() {
        val tracked = listOf(
            TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null),
            TrackedPurchase(2, PaymentRef(Marketplace.BUILTBYBIT, "43-8"), "8", 6L, 11L, null),
        )
        val firstUrl = "$base/licenses?resource_ids=42,43&buyer_ids=7,8$tail"
        val secondUrl = "$base/licenses?resource_ids=42,43&buyer_ids=7,8,9$tail"
        val partial = FakeFetcher().answerJson(firstUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(probeUrl(43), probeOf(43)).answerJson(secondUrl, canaryAnswer.replace("\"buyer_id\":9", "\"buyer_id\":8"))

        val warned = logged { refresh(provider(partial), tracked) }

        assertEquals(listOf("second answer lacked the canary or a buyer of the first answer, purchases of resources [42, 43] stay unknown"), warned)

        val empty = FakeFetcher().answerJson(firstUrl, emptyList).answerJson(probeUrl(42), probeOf(42))
            .answerJson(probeUrl(43), probeOf(43)).answerJson(secondUrl, emptyList)

        assertEquals(emptyList(), logged { refresh(provider(empty), tracked) })
    }

    @Test
    fun `a claim without a valid buyer id and transaction id is refused before any request`() {
        val fetcher = FakeFetcher()

        assertEquals(ProviderResult.InvalidClaim, lookup(fetcher, "7", null))
        assertEquals(ProviderResult.InvalidClaim, lookup(fetcher, "abc", "TX-1"))
        assertEquals(ProviderResult.InvalidClaim, lookup(fetcher, "007", "TX-1"))
        assertEquals(ProviderResult.InvalidClaim, lookup(fetcher, "7", "TX-1&buyer_ids%5B%5D=8"))
        assertEquals(emptyList(), fetcher.requests)
    }

    @Test
    fun `a manual buyer id names the payment a license of that buyer names, and an id or listing that cannot be read names none`() {
        val provider = provider(FakeFetcher())

        assertEquals(PaymentRef(Marketplace.BUILTBYBIT, "42-7"), provider.manualPayment(" 7 ", listings[0]))
        assertEquals(BuiltByBitLicense(42, 7, PurchaseState.Absent).payment, provider.manualPayment("7", listings[0]))
        listOf("", "0", "007", "-7", "7-8", "abc", "12345678901").forEach { assertEquals(null, provider.manualPayment(it, listings[0]), it) }
        assertEquals(null, provider.manualPayment("7", listings[1]))
    }
}
