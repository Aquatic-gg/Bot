package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitLicense
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitOAuthClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitProvider
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.voxel.VoxelClient
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.stats.source.FakeFetcher
import gg.aquatic.bot.testkit.OperationBarrier
import gg.aquatic.bot.verify.review.ClaimFlag
import gg.aquatic.bot.verify.review.DecideResult
import gg.aquatic.bot.verify.review.ReviewCard
import gg.aquatic.bot.verify.review.ReviewChannel
import gg.aquatic.bot.verify.review.ReviewOtherClaims
import gg.aquatic.bot.verify.review.ReviewService
import gg.aquatic.bot.verify.review.ReviewStore
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class VerifyFlowIT {
    private class FakeProvider(override val marketplace: Marketplace) : MarketplaceProvider {
        var answer: ProviderResult<List<MarketplacePurchase>> = ProviderResult.InvalidClaim
        var calls = 0
        var lookupBarrier: OperationBarrier? = null
        override val maxBatch: Int = 10
        override val prompt: ClaimPrompt = ClaimPrompt("Transaction", 50, "Account", 50)

        // The real BuiltByBit mapping, so a manual payment and a purchase are spelled by the code under test, not by the test.
        override fun manualPayment(input: String, listing: ListingRef): PaymentRef? =
            if (marketplace == Marketplace.BUILTBYBIT) REAL.manualPayment(input, listing) else null

        override suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>> {
            calls++
            lookupBarrier?.pause()
            return answer
        }

        override suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>> =
            ProviderResult.Ok(emptyMap())

        private companion object {
            val REAL = BuiltByBitProvider(BuiltByBitClient({ error("the manual route never calls the marketplace") }, "test-token-not-real"))
        }
    }

    private class RecordingChannel : ReviewChannel {
        val flags = mutableListOf<ClaimFlag>()
        val cards = mutableListOf<ReviewCard>()

        override suspend fun problems(): List<String> = emptyList()

        override suspend fun postReview(card: ReviewCard): Long {
            cards += card
            return 1L
        }

        override suspend fun postFlag(flag: ClaimFlag) {
            flags += flag
        }

        override suspend fun postReminder(reviewId: Long) = error("unexpected reminder")

        override suspend fun markDecided(messageId: Long, text: String) = Unit
    }

    private val fixture = ExpiryFixture()
    private val privacy = ErasureService(fixture.database, fixture.clock)
    private var productBarrier: OperationBarrier? = null
    private val channel = RecordingChannel()
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        fixture.clock,
    )
    private val links = PurchaseLinks(fixture.database)
    private val reviewStore = ReviewStore(fixture.database)
    private val cascade = LicenseCascade(
        fixture.grants,
        fixture.policies,
        fixture.dms,
        ReconcileTrigger { fixture.reconciled += it },
        LicenseInactiveListener { id, _, _ -> fixture.inactive += id },
        fixture.clock,
    )
    private val flags = ClaimFlags(
        fixture.audited,
        channel,
        fixture.clock,
        privacy.operations,
        AuditBurstLimit(fixture.clock, 100, "claim conflicts", LoggerFactory.getLogger(VerifyFlowIT::class.java)),
    )
    private val product = fixture.product()
    private val builtByBit = FakeProvider(Marketplace.BUILTBYBIT)
    private val spigot = FakeProvider(Marketplace.SPIGOTMC)
    private val providers = MarketplaceProviders(listOf(builtByBit, spigot))
    private val catalog = ProductCatalog(fixture.database)
    private val linker = PurchaseLinker(
        fixture.audited, VerificationGuard(punishments), fixture.licenses, LicenseSync(fixture.licenses, cascade), links, fixture.clock,
        ReviewOtherClaims(reviewStore),
    )
    private val reviews = ReviewService(
        fixture.audited, reviewStore, links, LicenseService(fixture.audited, fixture.licenses, fixture.policies, cascade, fixture.clock),
        fixture.licenses, punishments, channel, flags, fixture.dms, { id -> runBlocking { catalog.adminList() }.firstOrNull { it.id == id }?.name },
        fixture.clock, privacy.operations,
    )
    private var holderLookupFails = false
    private val service = verification(providers)

    private fun verification(registry: MarketplaceProviders) = VerifyService(
        registry,
        { listOf(ListingRef(product, RESOURCE.toString())) },
        linker,
        AttemptLimiter(fixture.clock),
        flags,
        { if (holderLookupFails) error("database unavailable") else links.claimantOf(it) ?: reviewStore.approvedClaimantOf(it) },
        reviews,
        {
            productBarrier?.pause()
            catalog.adminList()
        },
        fixture.audited,
        fixture.clock,
        privacy.operations,
    )
    private val claim = PurchaseClaim("42-7", "account")

    private companion object {
        const val RESOURCE = 42L
        const val STAFF = 111L
    }

    private fun purchase(marketplace: Marketplace, ref: String = "42-7") =
        MarketplacePurchase(PaymentRef(marketplace, ref), "7", product, null, PurchaseState.Active(null))

    private fun claim(user: Long, marketplace: Marketplace) = runBlocking { service.claim(user, marketplace, claim) }

    private fun auditRows(action: String): Int = runBlocking {
        fixture.database.transaction { AuditTable.selectAll().where { AuditTable.action eq action }.count().toInt() }
    }

    private fun provider(marketplace: Marketplace) = if (marketplace == Marketplace.BUILTBYBIT) builtByBit else spigot

    private fun bought(buyer: Long) = BuiltByBitLicense(RESOURCE, buyer, PurchaseState.Active(null)).toPurchase(product)

    private fun manual(user: Long, buyer: String?) = runBlocking {
        service.manual(user, Marketplace.BUILTBYBIT, "crates", "proof.png", "image/png", 1000, "https://cdn.discordapp.com/attachments/1/2/proof.png", buyer, null)
    }

    @Test
    fun `Voxel relisting while the purchase request is in flight cannot grant access`() = runBlocking {
        fixture.voxelListing(RESOURCE)
        val barrier = OperationBarrier()
        val engine = MockEngine { request ->
            val form = (request.body as FormDataContent).formData
            val data = when {
                form["api_key"] != null -> {
                    barrier.pause()
                    """"resource":{"id":"42","purchaseValid":true,"purchaseStatus":"Confirmed"},"user":{"id":7}"""
                }
                form["token"] != null -> """"result":{"user":{"id":7}}"""
                else -> {
                    val url = "https://voxel.shop/account/verify-token?service=gg.aquatic.Discord&nonce=${form["nonce"]}&redirect=&tok=sample"
                    """"result":{"url":"$url"}"""
                }
            }
            respond("""{"response":{"success":true,$data}}""")
        }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val voxel = verification(MarketplaceProviders(listOf(VoxelProvider(client))))
            val nonce = assertNotNull(voxel.startVoxel(1, 2, ListingRef(product, "42"))).first
            val pending = async { voxel.finishVoxel(1, 2, nonce, "proof") }
            barrier.awaitEntry()
            try {
                fixture.voxelListing(43)
            } finally {
                barrier.release()
            }
            assertEquals(VerifyText.VOXEL_PRODUCT, pending.await())
            assertTrue(fixture.licenses.licensesOf(2).isEmpty())
            assertNull(links.find(PaymentRef(Marketplace.POLYMART, "42-7")))
        }
    }

    @Test
    fun `Voxel manual timed approval and automatic links exclude each other for either claimant`() = runBlocking {
        fixture.voxelListing(RESOURCE)
        val market = Marketplace.POLYMART
        VoxelClient("sample", HttpClient(MockEngine { error("unexpected request") })).use { client ->
            val voxel = verification(MarketplaceProviders(listOf(VoxelProvider(client))))
            suspend fun submit(user: Long, buyer: String) = voxel.manual(
                user, market, "crates", "proof.png", "image/png", 1000, "https://cdn.discordapp.com/attachments/1/2/proof.png", buyer, null,
            )
            assertEquals(VerifyText.submitted(), submit(1, "7"))
            val approved = reviews.decide(STAFF, true, lastReview().id, true, checkNotNull(Reason.parse("proof checked")), Duration.ofDays(1))
            assertTrue(approved is DecideResult.Approved)
            val before = fixture.licenses.licensesOf(1).single()
            assertNotNull(before.expiresAt)
            val purchase = purchase(market)
            assertEquals(LinkResult.ManuallyClaimed, linker.link(1, purchase) { error("self conflict") })
            assertEquals(LinkResult.AlreadyClaimed, linker.link(2, purchase))
            assertEquals(listOf(before), fixture.licenses.licensesOf(1))
            assertNull(links.find(purchase.payment))
            val automatic = purchase(market, "42-8").copy(buyerRef = "8")
            assertTrue(linker.link(3, automatic) is LinkResult.Linked)
            assertEquals(VerifyText.ALREADY_LINKED, submit(3, "8"))
            assertEquals(VerifyText.CLAIMED, submit(2, "8"))
            assertEquals(1, fixture.licenses.licensesOf(3).size)
            assertTrue(fixture.licenses.licensesOf(2).isEmpty())
        }
    }

    private fun lastReview() = checkNotNull(runBlocking { reviewStore.find(channel.cards.last().reviewId) })

    private fun approve(reviewId: Long) = runBlocking {
        reviews.decide(STAFF, true, reviewId, true, checkNotNull(Reason.parse("proof checked")), null)
    }

    private suspend fun erase(user: Long) = privacy.confirm(privacy.request(user), STAFF, reviewed = true)

    @Test
    fun `erased payment refusals do not promise a staff report or disclose the erasure`() = runBlocking {
        val end = fixture.clock.instant().plusSeconds(60)
        val payment = PaymentRef(Marketplace.BUILTBYBIT, "42-7")
        val purchase = MarketplacePurchase(payment, "7", product, end, PurchaseState.Active(end))
        linker.link(12L, purchase)
        fixture.clock.advance(Duration.ofMinutes(2))
        assertEquals(ErasureResult.ERASED, erase(12L))
        builtByBit.answer = ProviderResult.Ok(listOf(bought(7)))
        val expected = "That purchase cannot be claimed again. Please contact staff if you need help."
        assertEquals(expected, service.claim(13L, Marketplace.BUILTBYBIT, claim))
        assertEquals(expected, manual(14L, "7"))
        assertTrue(channel.flags.isEmpty())
    }

    @Test
    fun `provider failures do not lock out manual recovery but mismatches do`() = runBlocking {
        val provider = BuiltByBitProvider(BuiltByBitClient(FakeFetcher(), "test"))
        val oauth = verification(MarketplaceProviders(listOf(provider)))
        repeat(5) {
            oauth.connect(5) { ProviderResult.Failed("unavailable") }
            oauth.connect(6) { ProviderResult.RateLimited(Duration.ofMinutes(1)) }
            oauth.connect(7) { ProviderResult.InvalidClaim }
            fixture.clock.advance(Duration.ofSeconds(16))
        }
        suspend fun submit(user: Long) = oauth.manual(
            user, Marketplace.BUILTBYBIT, "crates", "proof.png", "image/png", 1000,
            "https://cdn.discordapp.com/attachments/1/2/proof.png", null, null,
        )
        assertEquals(VerifyText.submitted(), submit(5))
        assertEquals(VerifyText.submitted(), submit(6))
        assertTrue(submit(7).startsWith("Too many failed attempts"))
    }

    @Test
    fun `verified identity links once and another member cannot take the license`() = runBlocking {
        val url = "https://api.builtbybit.com/v2/resources/creator/licenses?resource_ids=42&buyer_ids=7&page=1&per_page=100"
        val body = """{"result":"success","data":{"licenses":[{"content_type":"resource","content_id":42,"buyer_id":7,"permanent":true,"active":true}],"stats":{"page":1,"per_page":100,"total":1,"max_page":1}}}"""
        val fetcher = FakeFetcher()
        val provider = BuiltByBitProvider(BuiltByBitClient(fetcher, "test"))
        val oauth = verification(MarketplaceProviders(listOf(provider)))
        suspend fun connect(member: Long): ConnectionResult {
            fetcher.answerJson(url, body)
            return oauth.connect(member) { ProviderResult.Ok(BuiltByBitOAuthClient.Identity(7)) }
        }
        assertEquals(ConnectionResult.VERIFIED, connect(1))
        fixture.clock.advance(Duration.ofSeconds(16))
        assertEquals(ConnectionResult.VERIFIED, connect(1))
        assertEquals(ConnectionResult.FAILED, connect(2))
        val license = fixture.licenses.licensesOf(1).single()
        fixture.audited.write(Actor.Staff(STAFF), checkNotNull(Reason.parse("staff revocation"))) {
            fixture.licenses.revoke(it, license.id)
        }
        fixture.clock.advance(Duration.ofSeconds(16))
        assertEquals(ConnectionResult.NO_LICENSE, connect(1))
        fetcher.answerJson(url, body.replace("\"active\":true", "\"active\":false"))
        assertEquals(ConnectionResult.NO_LICENSE, oauth.connect(3) { ProviderResult.Ok(BuiltByBitOAuthClient.Identity(7)) })
        assertTrue(fixture.licenses.licensesOf(3).isEmpty())
        assertEquals(1, fixture.licenses.licensesOf(1).size)
        assertTrue(fixture.licenses.licensesOf(2).isEmpty())
    }

    @Test
    fun `erasure cannot overtake the lookup of a new purchase`() = runBlocking {
        val lookup = OperationBarrier()
        builtByBit.lookupBarrier = lookup
        builtByBit.answer = ProviderResult.Ok(listOf(bought(7)))
        val pending = async { service.claim(1L, Marketplace.BUILTBYBIT, claim) }
        lookup.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(1L))
        assertEquals(ErasureResult.ERASED, erase(2L))
        lookup.release()
        assertTrue("Crates" in pending.await())
        assertEquals(1, fixture.licenses.licensesOf(1L).size)
    }

    @Test
    fun `the fifth invalid lookup cannot recreate an erased subject with its lockout`() = runBlocking {
        repeat(4) {
            assertEquals(VerifyText.NO_MATCH, service.claim(5L, Marketplace.BUILTBYBIT, claim))
            fixture.clock.advance(Duration.ofSeconds(16))
        }
        val lookup = OperationBarrier()
        builtByBit.lookupBarrier = lookup
        val pending = async { service.claim(5L, Marketplace.BUILTBYBIT, claim) }
        lookup.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(5L))
        lookup.release()
        assertEquals(VerifyText.NO_MATCH, pending.await())
        assertEquals(1, auditRows("verify.rate_limited"))
        assertEquals(ErasureResult.ERASED, erase(5L))
    }

    @Test
    fun `cancelling a manual proof during product lookup releases the request`() = runBlocking {
        val lookup = OperationBarrier()
        productBarrier = lookup
        val pending = async {
            service.manual(1L, Marketplace.BUILTBYBIT, "crates", "proof.png", "image/png", 1000, "https://cdn.discordapp.com/attachments/1/2/proof.png", "7", null)
        }
        lookup.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(1L))
        pending.cancelAndJoin()
        assertEquals(ErasureResult.ERASED, erase(1L))
        assertTrue(channel.cards.isEmpty())
    }

    @Test
    fun `a manual review names the payment of the purchase flow, so a member approved by staff blocks the same buyer's purchase claim`() {
        assertEquals(VerifyText.submitted(), manual(1L, "7"))
        assertEquals("$RESOURCE-7", lastReview().paymentRef)
        assertTrue(approve(lastReview().id) is DecideResult.Approved)

        builtByBit.answer = ProviderResult.Ok(listOf(bought(7)))

        assertEquals(VerifyText.CLAIMED, claim(2L, Marketplace.BUILTBYBIT))
        assertEquals(listOf(ClaimFlag(Marketplace.BUILTBYBIT, "$RESOURCE-7", 2L, 1L)), channel.flags)
        assertEquals(emptyList(), runBlocking { fixture.licenses.licensesOf(2L) })
    }

    @Test
    fun `a payment a purchase linked is refused to a manual review of the same buyer id and flagged`() {
        builtByBit.answer = ProviderResult.Ok(listOf(bought(7)))
        claim(1L, Marketplace.BUILTBYBIT)

        assertEquals(VerifyText.CLAIMED, manual(2L, "7"))

        assertEquals(listOf(ClaimFlag(Marketplace.BUILTBYBIT, "$RESOURCE-7", 2L, 1L)), channel.flags)
        assertEquals(emptyList(), channel.cards)
        assertEquals(VerifyText.ALREADY_LINKED, manual(1L, "7"))
    }

    @Test
    fun `a review pending before the purchase linked the same payment cannot be approved afterwards`() {
        assertEquals(VerifyText.submitted(), manual(2L, "7"))
        val pending = lastReview().id
        builtByBit.answer = ProviderResult.Ok(listOf(bought(7)))
        claim(1L, Marketplace.BUILTBYBIT)

        assertEquals(DecideResult.ClaimedByOther, approve(pending))

        assertEquals(emptyList(), runBlocking { fixture.licenses.licensesOf(2L) })
    }

    @Test
    fun `a buyer id the provider cannot read is refused, and a review without one names no payment`() {
        assertEquals(VerifyText.INVALID_PAYMENT, manual(1L, "not-a-number"))
        assertEquals(VerifyText.INVALID_PAYMENT, manual(1L, "0"))
        assertEquals(emptyList(), channel.cards)

        assertEquals(VerifyText.submitted(), manual(1L, null))
        assertNull(lastReview().paymentRef)
    }

    @Test
    fun `a buyer id for a marketplace without a provider is refused instead of dropped`() {
        val reply = runBlocking {
            service.manual(1L, Marketplace.POLYMART, "crates", "proof.png", "image/png", 1000, "https://cdn.discordapp.com/attachments/1/2/proof.png", "7", null)
        }

        assertEquals(VerifyText.NO_BUYER_ID, reply)
        assertEquals(emptyList(), channel.cards)
    }

    @Test
    fun `a valid claim gives a license of the marketplace and a purchase row, and the reply names the product`() {
        for (marketplace in listOf(Marketplace.BUILTBYBIT, Marketplace.SPIGOTMC)) {
            val user = 100L + marketplace.ordinal
            provider(marketplace).answer = ProviderResult.Ok(listOf(purchase(marketplace)))

            val reply = claim(user, marketplace)

            assertTrue("Crates" in reply, reply)
            val license = runBlocking { fixture.licenses.licensesOf(user) }.single()
            assertEquals(LicenseSource.valueOf(marketplace.name), license.source)
            assertNotNull(runBlocking { links.find(PaymentRef(marketplace, "42-7")) })
        }
    }

    @Test
    fun `a payment another member holds gives the claimed reply without the holder, one staff flag and one audit row, and the license stays`() {
        val holder = 1_111_111L
        val other = 2_222_222L
        builtByBit.answer = ProviderResult.Ok(listOf(purchase(Marketplace.BUILTBYBIT)))
        claim(holder, Marketplace.BUILTBYBIT)
        fixture.clock.advance(Duration.ofMinutes(1))

        val reply = claim(other, Marketplace.BUILTBYBIT)

        assertEquals(VerifyText.CLAIMED, reply)
        assertFalse(holder.toString() in reply || "<@" in reply)
        assertEquals(listOf(ClaimFlag(Marketplace.BUILTBYBIT, "42-7", other, holder)), channel.flags)
        assertEquals(1, auditRows("verify.claim_conflict"))
        assertEquals(emptyList(), runBlocking { fixture.licenses.licensesOf(other) })
        assertEquals(holder, runBlocking { fixture.licenses.licensesOf(holder) }.single().holderDiscordId)
    }

    @Test
    fun `a failing holder lookup leaves the reply of a conflicting claim as it is and flags nothing`() {
        val holder = 1_111_111L
        val other = 2_222_222L
        builtByBit.answer = ProviderResult.Ok(listOf(purchase(Marketplace.BUILTBYBIT)))
        claim(holder, Marketplace.BUILTBYBIT)
        fixture.clock.advance(Duration.ofMinutes(1))
        holderLookupFails = true

        val reply = claim(other, Marketplace.BUILTBYBIT)

        assertEquals(VerifyText.CLAIMED, reply)
        assertEquals("That purchase cannot be claimed again. Please contact staff if you need help.", reply)
        assertEquals(emptyList(), channel.flags)
    }

    @Test
    fun `five refused claims lock the member out and the sixth makes no provider call`() {
        val user = 5L
        repeat(5) {
            assertEquals(VerifyText.NO_MATCH, claim(user, Marketplace.BUILTBYBIT))
            fixture.clock.advance(Duration.ofSeconds(16))
        }
        assertEquals(5, builtByBit.calls)

        val reply = claim(user, Marketplace.BUILTBYBIT)

        assertEquals(5, builtByBit.calls)
        assertTrue(reply != VerifyText.NO_MATCH && "minute" in reply, reply)
        assertEquals(1, auditRows("verify.rate_limited"))
    }

    @Test
    fun `a provider that is rate limited or failing is not counted against the member`() {
        val user = 6L
        repeat(8) { index ->
            builtByBit.answer = if (index % 2 == 0) ProviderResult.RateLimited(Duration.ofSeconds(30)) else ProviderResult.Failed("down")
            assertEquals(VerifyText.PROVIDER_DOWN, claim(user, Marketplace.BUILTBYBIT))
            fixture.clock.advance(Duration.ofSeconds(16))
        }

        builtByBit.answer = ProviderResult.Ok(listOf(purchase(Marketplace.BUILTBYBIT)))

        assertTrue("Crates" in claim(user, Marketplace.BUILTBYBIT))
    }

    @Test
    fun `a blacklisted member is refused and nothing is written`() {
        val user = 9L
        runBlocking { ChargebackHook(punishments).chargeback(PaymentRef(Marketplace.BUILTBYBIT, "42-7"), user) }
        builtByBit.answer = ProviderResult.Ok(listOf(purchase(Marketplace.BUILTBYBIT)))

        assertEquals(VerifyText.BLACKLISTED, claim(user, Marketplace.BUILTBYBIT))

        assertEquals(emptyList(), runBlocking { fixture.licenses.licensesOf(user) })
        assertNull(runBlocking { links.find(PaymentRef(Marketplace.BUILTBYBIT, "42-7")) })
    }
}
