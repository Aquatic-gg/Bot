package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.stats.source.FakeFetcher
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BuiltByBitProviderTest {
    private val base = "https://api.builtbybit.com/v2/resources/creator"
    private val tail = "&page=1&per_page=100"
    private val listings = listOf(ListingRef(5L, "42"), ListingRef(6L, "not-a-number"))
    private val purchasesUrl = "$base/purchases?resource_ids%5B%5D=42&buyer_ids%5B%5D=7&external_tids%5B%5D=TX-1$tail"
    private val licensesUrl = "$base/licenses?resource_ids%5B%5D=42&buyer_ids%5B%5D=7$tail"

    private fun provider(fetcher: FakeFetcher) = BuiltByBitProvider(BuiltByBitClient(fetcher, "test-token-not-real"))

    private fun lookup(fetcher: FakeFetcher, proof: String, account: String?) =
        runBlocking { provider(fetcher).lookup(PurchaseClaim(proof, account), listings) }

    private fun purchases(buyer: Int, tid: String?) = """{"data":{"purchases":[{"purchase_id":900,"content_id":42,"buyer_id":$buyer,"external_tid":${tid?.let { "\"$it\"" }}}],"stats":{"max_page":1}}}"""

    private val noPurchases = """{"data":{"purchases":[],"stats":{"max_page":1}}}"""
    private val oneLicense = """{"data":{"licenses":[{"content_id":42,"buyer_id":7,"permanent":true,"active":true}],"stats":{"max_page":1}}}"""

    @Test
    fun `a purchase the licenses answer does not return is reported absent, one it returns keeps its state`() {
        val tracked = listOf(
            TrackedPurchase(1, PaymentRef(Marketplace.BUILTBYBIT, "42-7"), "7", 5L, 10L, null),
            TrackedPurchase(2, PaymentRef(Marketplace.BUILTBYBIT, "42-8"), "8", 5L, 11L, null),
        )
        val url = "$base/licenses?resource_ids%5B%5D=42&buyer_ids%5B%5D=7&buyer_ids%5B%5D=8$tail"
        val fetcher = FakeFetcher().answerJson(url, oneLicense)

        val result = runBlocking { provider(fetcher).refresh(tracked) }

        assertEquals(
            mapOf(tracked[0].payment to PurchaseState.Active(null), tracked[1].payment to PurchaseState.Absent),
            assertIs<ProviderResult.Ok<Map<PaymentRef, PurchaseState>>>(result).value,
        )
    }

    @Test
    fun `a claim with the right buyer and transaction gets the buyer's licenses for the listed products`() {
        val fetcher = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-1")).answerJson(licensesUrl, oneLicense)

        val result = assertIs<ProviderResult.Ok<List<MarketplacePurchase>>>(lookup(fetcher, "7", "TX-1"))

        assertEquals(listOf(5L), result.value.map { it.productId })
        assertEquals(listOf(PaymentRef(Marketplace.BUILTBYBIT, "42-7")), result.value.map { it.payment })
    }

    @Test
    fun `a transaction that is not the buyer's, or another buyer's, proves nothing and no license is read`() {
        val none = FakeFetcher().answerJson(purchasesUrl, noPurchases)
        val otherBuyer = FakeFetcher().answerJson(purchasesUrl, purchases(8, "TX-1"))
        val otherTransaction = FakeFetcher().answerJson(purchasesUrl, purchases(7, "TX-2"))

        for (fetcher in listOf(none, otherBuyer, otherTransaction)) {
            assertEquals(ProviderResult.InvalidClaim, lookup(fetcher, "7", "TX-1"))
            assertEquals(listOf(purchasesUrl), fetcher.requests.map { it.url })
        }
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
