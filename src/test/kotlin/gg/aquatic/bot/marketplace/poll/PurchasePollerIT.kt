package gg.aquatic.bot.marketplace.poll

import gg.aquatic.bot.marketplace.voxel.VoxelClient
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.marketplace.EndedKind
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.TrackedPurchase
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.punishment.VerificationVerdict
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Tag("integration")
class PurchasePollerIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val mk = Marketplace.BUILTBYBIT
    private val store = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val guard = VerificationGuard(store)
    private val links = PurchaseLinks(fixture.database)
    private val sync = LicenseSync(
        fixture.licenses,
        LicenseCascade(
            fixture.grants,
            fixture.policies,
            fixture.dms,
            ReconcileTrigger { fixture.reconciled += it },
            LicenseInactiveListener { id, _, _ -> fixture.inactive += id },
            clock,
        ),
    )
    private val linker = PurchaseLinker(fixture.audited, guard, fixture.licenses, sync, links, clock)
    private val product = fixture.product()
    private val provider = ScriptedProvider()
    private val hook = ChargebackHook(store)
    private val start = clock.instant()
    private val holder = 1000L
    private val first = PaymentRef(mk, "42-7")
    private val second = PaymentRef(mk, "42-8")

    private fun poller(provider: MarketplaceProvider = this.provider, hook: ChargebackHook = this.hook) =
        PurchasePoller(provider, fixture.database, fixture.audited, links, fixture.licenses, sync, hook)

    private fun run(poller: PurchasePoller = poller()) = runBlocking { poller.runOnce(clock.instant()) }

    private fun link(user: Long, payment: PaymentRef, expiresAt: Instant? = start.plus(Duration.ofDays(10))): License {
        val buyer = payment.reference.substringAfter('-')
        val purchase = MarketplacePurchase(payment, buyer, product, expiresAt, PurchaseState.Active(expiresAt))
        return assertIs<LinkResult.Linked>(runBlocking { linker.link(user, purchase) }).license
    }

    private fun row(payment: PaymentRef) = checkNotNull(runBlocking { links.find(payment) })

    private fun licenseOf(user: Long) = runBlocking { fixture.licenses.licensesOf(user) }.single()

    private fun answers(state: PurchaseState) {
        provider.answer = { tracked -> ProviderResult.Ok(tracked.associate { it.payment to state }) }
    }

    private fun leavesOut(missing: PaymentRef) {
        provider.answer = { tracked ->
            ProviderResult.Ok(tracked.associate { it.payment to if (it.payment == missing) PurchaseState.Absent else PurchaseState.Active(null) })
        }
    }

    private fun blacklisted(payment: PaymentRef) =
        runBlocking { guard.check(5555L, payment) } == VerificationVerdict.BlacklistedPayment

    @Test
    fun `a renewal moves the expiry on and an earlier report never shortens the license`() {
        val license = link(holder, first)
        answers(PurchaseState.Active(start.plus(Duration.ofDays(40))))
        run()
        assertEquals(start.plus(Duration.ofDays(40)), licenseOf(holder).expiresAt)

        answers(PurchaseState.Active(start.plus(Duration.ofDays(20))))
        run()

        assertEquals(start.plus(Duration.ofDays(40)), licenseOf(holder).expiresAt)
        assertEquals(license.id, row(first).licenseId)
        assertEquals(0, row(first).misses)
    }

    @Test
    fun `a purchase missing once ends nothing, and is refunded only by a second miss half an hour later`() {
        val license = link(holder, first)
        link(holder + 1, second)
        fixture.subuser(license.id, 2000L)
        leavesOut(first)

        run()
        assertEquals(1, row(first).misses)
        assertEquals(LicenseStatus.ACTIVE, licenseOf(holder).status)

        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
        assertEquals(LicenseStatus.REFUNDED, licenseOf(holder).status)
        assertEquals(mapOf(2000L to "ENDED"), fixture.grantStatuses(license.id))
        assertNotNull(row(first).blacklistedAt)
        assertEquals(true, blacklisted(first))
        assertEquals(VerificationVerdict.BlacklistedUser, runBlocking { guard.check(holder, second) })
    }

    @Test
    fun `two misses five minutes apart are not a refund`() {
        link(holder, first)
        link(holder + 1, second)
        leavesOut(first)

        run()
        clock.advance(Duration.ofMinutes(5))
        run()

        assertEquals(PurchaseLinkStatus.ACTIVE, row(first).status)
        assertEquals(2, row(first).misses)
        assertEquals(LicenseStatus.ACTIVE, licenseOf(holder).status)
    }

    @Test
    fun `a temporary license missing after its end date expired and is not blacklisted`() {
        link(holder, first)
        clock.advance(Duration.ofDays(11))
        answers(PurchaseState.Absent)

        run()

        assertEquals(PurchaseLinkStatus.EXPIRED, row(first).status)
        assertNull(row(first).blacklistedAt)
        assertEquals(false, blacklisted(first))
        assertEquals(LicenseStatus.ACTIVE, licenseOf(holder).status)
    }

    @Test
    fun `a purchase the marketplace says was disputed is refunded at once`() {
        link(holder, first)
        answers(PurchaseState.Ended(EndedKind.DISPUTED))

        run()

        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
        assertEquals(true, blacklisted(first))
    }

    @Test
    fun `Voxel outage retains the cursor and throttling pauses the provider across runs`() {
        fixture.voxelListing(42)
        val payment = PaymentRef(Marketplace.POLYMART, "42-7")
        link(holder, payment)
        link(holder + 1, PaymentRef(Marketplace.POLYMART, "42-8"))
        var status = HttpStatusCode.ServiceUnavailable
        val engine = MockEngine { respond("", status, headersOf("Retry-After", "90")) }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val voxel = VoxelProvider(client)
            run(poller(voxel))
            assertEquals(1, engine.requestHistory.size)
            assertEquals(PollState(0L, null), runBlocking { links.pollState(voxel.marketplace) })
            status = HttpStatusCode.TooManyRequests
            run(poller(voxel))
            assertEquals(PollState(0L, clock.instant().plusSeconds(90)), runBlocking { links.pollState(voxel.marketplace) })
            run(poller(voxel))
            assertEquals(2, engine.requestHistory.size)
            assertEquals(0, row(payment).misses)
            assertNull(row(payment).lastSeenAt)
        }
    }

    @Test
    fun `a failed call changes nothing and the next run asks about the same purchases`() {
        link(holder, first)
        provider.answer = { ProviderResult.Failed("http 500") }
        run()
        assertEquals(PollState(0L, null), runBlocking { links.pollState(mk) })
        assertEquals(0, row(first).misses)

        answers(PurchaseState.Active(null))
        run()

        assertEquals(listOf(listOf(row(first).id), listOf(row(first).id)), provider.calls)
        assertNotNull(row(first).lastSeenAt)
    }

    @Test
    fun `a rate limit pauses across a restart and polling resumes at the stored cursor`() {
        link(holder, first)
        link(holder + 1, second)
        val small = ScriptedProvider(maxBatch = 1)
        var asked = 0
        small.answer = { tracked ->
            if (++asked == 2) ProviderResult.RateLimited(Duration.ofMinutes(2)) else ProviderResult.Ok(tracked.associate { it.payment to PurchaseState.Active(null) })
        }
        run(poller(small))
        val stored = runBlocking { links.pollState(mk) }
        assertEquals(row(first).id, stored.cursorId)
        assertEquals(clock.instant().plus(Duration.ofMinutes(2)), stored.pausedUntil)

        clock.advance(Duration.ofMinutes(1))
        run(poller(small))
        assertEquals(2, small.calls.size)

        clock.advance(Duration.ofMinutes(2))
        small.answer = { tracked -> ProviderResult.Ok(tracked.associate { it.payment to PurchaseState.Active(null) }) }
        run(poller(small))
        assertEquals(listOf(row(first).id), small.calls[0])
        assertEquals(listOf(row(second).id), small.calls[2])
    }

    @Test
    fun `a chargeback that fails leaves the purchase refunded and the next run blacklists it without asking the provider`() {
        link(holder, first)
        answers(PurchaseState.Ended(EndedKind.REFUNDED))
        val down = mockk<ChargebackHook>()
        coEvery { down.chargeback(any(), any()) } throws IllegalStateException("punishments down")

        run(poller(hook = down))
        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
        assertNull(row(first).blacklistedAt)

        run()

        assertNotNull(row(first).blacklistedAt)
        assertEquals(true, blacklisted(first))
        assertEquals(1, provider.calls.size)
    }

    @Test
    fun `a batch whose cursor another poller moved meanwhile is dropped and counts no miss`() {
        link(holder, first)
        provider.answer = {
            runBlocking {
                fixture.audited.write(Actor.System("other-instance"), checkNotNull(Reason.parse("moved"))) { scope ->
                    scope.noChange()
                    links.lockPollState(scope, mk)
                    links.setCursor(scope, mk, 99L)
                }
            }
            ProviderResult.Ok(emptyMap())
        }

        run()

        assertEquals(0, row(first).misses)
        assertEquals(99L, runBlocking { links.pollState(mk) }.cursorId)
    }

    @Test
    fun `a refund of a license staff suspended blacklists the payment and leaves the license alone`() {
        val license = link(holder, first)
        runBlocking {
            fixture.audited.write(Actor.Staff(111L), checkNotNull(Reason.parse("suspended"))) { fixture.licenses.setStaffSuspended(it, license.id, true) }
        }
        link(holder + 1, second)
        leavesOut(first)

        run()
        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
        assertEquals(true, blacklisted(first))
        assertEquals(LicenseStatus.ACTIVE, licenseOf(holder).status)
        assertEquals(true, licenseOf(holder).staffSuspended)
    }

    @Test
    fun `a temporary license staff extended expires when the marketplace ends it, it is not read as a refund`() {
        val license = link(holder, first, start.plus(Duration.ofDays(10)))
        runBlocking {
            fixture.audited.write(Actor.Staff(111L), checkNotNull(Reason.parse("extended"))) {
                fixture.licenses.setExpiry(it, license.id, start.plus(Duration.ofDays(60)))
            }
        }
        answers(PurchaseState.Active(start.plus(Duration.ofDays(10))))
        run()
        assertEquals(start.plus(Duration.ofDays(60)), licenseOf(holder).expiresAt)
        assertEquals(start.plus(Duration.ofDays(10)), row(first).lastExpiresAt)

        clock.advance(Duration.ofDays(11))
        answers(PurchaseState.Absent)
        run()
        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.EXPIRED, row(first).status)
        assertNull(row(first).blacklistedAt)
        assertEquals(false, blacklisted(first))
        assertEquals(LicenseStatus.ACTIVE, licenseOf(holder).status)
        assertEquals(start.plus(Duration.ofDays(60)), licenseOf(holder).expiresAt)
    }

    @Test
    fun `a purchase the provider cannot read does not stop the ones after it, and is skipped alone`() {
        link(holder, first)
        link(holder + 1, second)
        val third = PaymentRef(mk, "42-9")
        link(holder + 2, third)
        val poison = row(second).id
        provider.answer = { tracked ->
            if (poison in tracked.map { it.id }) ProviderResult.Failed("malformed license", unreadable = true)
            else ProviderResult.Ok(tracked.associate { it.payment to PurchaseState.Active(null) })
        }

        run()

        assertNotNull(row(first).lastSeenAt)
        assertNull(row(second).lastSeenAt)
        assertNotNull(row(third).lastSeenAt)
        assertEquals(0, row(second).misses)
        assertEquals(PurchaseLinkStatus.ACTIVE, row(second).status)
    }

    @Test
    fun `a failure that is not about unreadable records stops the run without splitting the batch`() {
        link(holder, first)
        link(holder + 1, second)
        provider.answer = { ProviderResult.Failed("http 500") }

        run()

        assertEquals(1, provider.calls.size)
        assertEquals(PollState(0L, null), runBlocking { links.pollState(mk) })
    }

    @Test
    fun `an unknown answer counts no miss, so a wrong token refunds nobody`() {
        link(holder, first)
        link(holder + 1, second)
        answers(PurchaseState.Unknown)

        run()
        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.ACTIVE, row(first).status)
        assertEquals(PurchaseLinkStatus.ACTIVE, row(second).status)
        assertEquals(0, row(first).misses)
        assertEquals(0, row(second).misses)
        assertEquals(false, blacklisted(first))
    }

    @Test
    fun `a single tracked purchase the answer does not list is refunded after two misses 30 minutes apart`() {
        link(holder, first)
        answers(PurchaseState.Absent)

        run()
        assertEquals(1, row(first).misses)
        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
        assertEquals(true, blacklisted(first))
    }

    @Test
    fun `a single tracked purchase the provider cannot prove it sees counts no miss`() {
        link(holder, first)
        answers(PurchaseState.Unknown)

        run()
        clock.advance(Duration.ofMinutes(31))
        run()

        assertEquals(PurchaseLinkStatus.ACTIVE, row(first).status)
        assertEquals(0, row(first).misses)
        assertEquals(false, blacklisted(first))
    }

    @Test
    fun `an unknown pass between two misses neither resets nor adds a miss`() {
        link(holder, first)
        answers(PurchaseState.Absent)
        run()
        clock.advance(Duration.ofMinutes(16))
        answers(PurchaseState.Unknown)
        run()
        assertEquals(1, row(first).misses)
        assertEquals(PurchaseLinkStatus.ACTIVE, row(first).status)

        clock.advance(Duration.ofMinutes(15))
        answers(PurchaseState.Absent)
        run()

        assertEquals(PurchaseLinkStatus.REFUNDED, row(first).status)
    }

    @Test
    fun `an unknown answer for a purchase past its reported end still expires it, without a miss`() {
        link(holder, first)
        clock.advance(Duration.ofDays(11))
        answers(PurchaseState.Unknown)

        run()

        assertEquals(PurchaseLinkStatus.EXPIRED, row(first).status)
        assertEquals(false, blacklisted(first))
    }

    @Test
    fun `a batch of one purchase is asked alone`() {
        val third = PaymentRef(mk, "42-9")
        link(holder, first)
        link(holder + 1, second)
        link(holder + 2, third)
        val small = ScriptedProvider(maxBatch = 2)
        small.answer = { tracked -> ProviderResult.Ok(tracked.associate { it.payment to PurchaseState.Active(null) }) }

        run(poller(small))

        assertEquals(listOf(row(third).id), small.calls.single { row(third).id in it })
    }

    @Test
    fun `an answer that lists some purchases still counts a miss for the one it left out`() {
        link(holder, first)
        link(holder + 1, second)
        provider.answer = { tracked -> ProviderResult.Ok(tracked.filter { it.payment == first }.associate { it.payment to PurchaseState.Active(null) }) }

        run()

        assertEquals(0, row(first).misses)
        assertEquals(1, row(second).misses)
    }

    @Test
    fun `a temporary license the marketplace reports with an end already past is expired and no longer polled`() {
        link(holder, first)
        clock.advance(Duration.ofDays(11))
        answers(PurchaseState.Active(start.plus(Duration.ofDays(10))))

        run()

        assertEquals(PurchaseLinkStatus.EXPIRED, row(first).status)
        run()
        assertEquals(1, provider.calls.size)
    }

    @Test
    fun `a chargeback the punishment store does not accept is not asked again at every run`() {
        link(holder, first)
        answers(PurchaseState.Ended(EndedKind.REFUNDED))
        val refusing = mockk<ChargebackHook>()
        coEvery { refusing.chargeback(any(), any()) } returns PunishResult.NotFound

        val poller = poller(hook = refusing)
        run(poller)
        run(poller)
        coVerify(exactly = 1) { refusing.chargeback(any(), any()) }

        clock.advance(Duration.ofHours(7))
        run(poller)
        coVerify(exactly = 2) { refusing.chargeback(any(), any()) }
    }

    private class ScriptedProvider(override val maxBatch: Int = 50) : MarketplaceProvider {
        override val marketplace = Marketplace.BUILTBYBIT
        val calls = mutableListOf<List<Long>>()
        var answer: (List<TrackedPurchase>) -> ProviderResult<Map<PaymentRef, PurchaseState>> = { ProviderResult.Failed("unscripted") }

        override suspend fun lookup(claim: PurchaseClaim, listings: List<ListingRef>): ProviderResult<List<MarketplacePurchase>> =
            error("the poller never looks a claim up")

        override suspend fun refresh(tracked: List<TrackedPurchase>): ProviderResult<Map<PaymentRef, PurchaseState>> {
            calls += tracked.map { it.id }
            return answer(tracked)
        }
    }
}
