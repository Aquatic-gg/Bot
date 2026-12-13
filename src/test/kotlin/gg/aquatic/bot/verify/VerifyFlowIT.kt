package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseLinker
import gg.aquatic.bot.marketplace.PurchaseLinks
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.verify.review.ClaimFlag
import gg.aquatic.bot.verify.review.ReviewCard
import gg.aquatic.bot.verify.review.ReviewChannel
import gg.aquatic.bot.verify.review.ReviewOtherClaims
import gg.aquatic.bot.verify.review.ReviewService
import gg.aquatic.bot.verify.review.ReviewStore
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
        override val maxBatch: Int = 10
        override val prompt: ClaimPrompt = ClaimPrompt("Transaction", 50, "Account", 50)

        override suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>> {
            calls++
            return answer
        }

        override suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>> =
            ProviderResult.Ok(emptyMap())
    }

    private class RecordingChannel : ReviewChannel {
        val flags = mutableListOf<ClaimFlag>()

        override suspend fun problems(): List<String> = emptyList()

        override suspend fun postReview(card: ReviewCard): Long = 1L

        override suspend fun postFlag(flag: ClaimFlag) {
            flags += flag
        }

        override suspend fun markDecided(messageId: Long, text: String) = Unit
    }

    private val fixture = ExpiryFixture()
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
        fixture.clock,
    )
    private val service = VerifyService(
        providers,
        { emptyList() },
        linker,
        AttemptLimiter(fixture.clock),
        flags,
        { links.claimantOf(it) ?: reviewStore.approvedClaimantOf(it) },
        reviews,
        { catalog.adminList() },
        fixture.audited,
        fixture.clock,
    )
    private val claim = PurchaseClaim("42-7", "account")

    private fun purchase(marketplace: Marketplace, ref: String = "42-7") =
        MarketplacePurchase(PaymentRef(marketplace, ref), "7", product, null, PurchaseState.Active(null))

    private fun claim(user: Long, marketplace: Marketplace) = runBlocking { service.claim(user, marketplace, claim) }

    private fun auditRows(action: String): Int = runBlocking {
        fixture.database.transaction { AuditTable.selectAll().where { AuditTable.action eq action }.count().toInt() }
    }

    private fun provider(marketplace: Marketplace) = if (marketplace == Marketplace.BUILTBYBIT) builtByBit else spigot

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
    fun `a payment another member holds gives a generic reply without the holder, one staff flag and one audit row, and the license stays`() {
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
