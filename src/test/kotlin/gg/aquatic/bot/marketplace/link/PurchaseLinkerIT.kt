package gg.aquatic.bot.marketplace.link

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.marketplace.EndedKind
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.punishment.VerificationVerdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class PurchaseLinkerIT {
    private val fixture = ExpiryFixture()
    private val store = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        fixture.clock,
    )
    private val links = PurchaseLinks(fixture.database)
    private val sync = LicenseSync(
        fixture.licenses,
        LicenseCascade(
            fixture.grants,
            fixture.policies,
            fixture.dms,
            ReconcileTrigger { fixture.reconciled += it },
            LicenseInactiveListener { id, _, _ -> fixture.inactive += id },
            fixture.clock,
        ),
    )
    private val linker = PurchaseLinker(fixture.audited, VerificationGuard(store), fixture.licenses, sync, links, fixture.clock)
    private val product = fixture.product()
    private val payment = PaymentRef(Marketplace.BUILTBYBIT, "42-7")
    private val end = fixture.clock.instant().plus(Duration.ofDays(30))

    private fun purchase(state: PurchaseState = PurchaseState.Active(end), payment: PaymentRef = this.payment) =
        MarketplacePurchase(payment, "7", product, (state as? PurchaseState.Active)?.expiresAt, state)

    private fun link(holder: Long, purchase: MarketplacePurchase = purchase()) = runBlocking { linker.link(holder, purchase) }

    private fun licensesOf(holder: Long) = runBlocking { fixture.licenses.licensesOf(holder) }

    @Test
    fun `a purchase gives its buyer a license of the marketplace with the purchase's expiry, tracked as active`() {
        val linked = assertIs<LinkResult.Linked>(link(1L))

        assertEquals(LicenseSource.BUILTBYBIT, linked.license.source)
        assertEquals(end, linked.license.expiresAt)
        assertEquals(LicenseStatus.ACTIVE, linked.license.status)
        val row = checkNotNull(runBlocking { links.find(payment) })
        assertEquals(linked.license.id, row.licenseId)
        assertEquals(PurchaseLinkStatus.ACTIVE, row.status)
        assertEquals(end, row.lastExpiresAt)
    }

    @Test
    fun `a permanent purchase gives a license without an expiry`() {
        val linked = assertIs<LinkResult.Linked>(link(1L, purchase(PurchaseState.Active(null))))

        assertEquals(null, linked.license.expiresAt)
    }

    @Test
    fun `a second member claiming the payment is refused and the first keeps the license`() {
        val first = assertIs<LinkResult.Linked>(link(1L))

        assertEquals(LinkResult.AlreadyClaimed, link(2L))
        assertEquals(emptyList(), licensesOf(2L))
        assertEquals(listOf(first.license), licensesOf(1L))
    }

    @Test
    fun `a manually claimed payment creates no license or link for either its holder or another member`() {
        val held = PurchaseLinker(fixture.audited, VerificationGuard(store), fixture.licenses, sync, links, fixture.clock) { _, ref ->
            if (ref == payment) 1L else null
        }

        assertEquals(LinkResult.AlreadyClaimed, runBlocking { held.link(2L, purchase()) })
        assertEquals(emptyList(), licensesOf(2L))
        assertEquals(null, runBlocking { links.find(payment) })
        assertEquals(LinkResult.ManuallyClaimed, runBlocking { held.link(1L, purchase()) })
        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(null, runBlocking { links.find(payment) })
    }

    @Test
    fun `the same member claiming again gets the same license and no second one`() {
        val first = assertIs<LinkResult.Linked>(link(1L))

        assertEquals(LinkResult.AlreadyLinked(first.license), link(1L))
        assertEquals(1, licensesOf(1L).size)
    }

    @Test
    fun `a member claiming again after the purchase was renewed past its ended row gets the newer expiry and the row is polled again`() {
        val first = assertIs<LinkResult.Linked>(link(1L))
        runBlocking {
            fixture.audited.write(Actor.System("test"), checkNotNull(Reason.parse("ended"))) { scope ->
                scope.noChange()
                links.setStatus(scope, checkNotNull(links.lockByPayment(scope, payment)).id, PurchaseLinkStatus.EXPIRED)
            }
        }
        fixture.clock.advance(Duration.ofDays(31))
        val renewed = fixture.clock.instant().plus(Duration.ofDays(30))

        val result = assertIs<LinkResult.Linked>(link(1L, purchase(PurchaseState.Active(renewed))))

        assertEquals(first.license.id, result.license.id)
        assertEquals(renewed, result.license.expiresAt)
        val row = checkNotNull(runBlocking { links.find(payment) })
        assertEquals(PurchaseLinkStatus.ACTIVE, row.status)
        assertEquals(renewed, row.lastExpiresAt)
        assertEquals(1, licensesOf(1L).size)
    }

    @Test
    fun `a claim of a stored purchase waits for the poll state before it locks the row, like the poller's commit`() {
        assertIs<LinkResult.Linked>(link(1L))
        runBlocking {
            fixture.audited.write(Actor.System("test"), checkNotNull(Reason.parse("ended"))) { scope ->
                scope.noChange()
                links.setStatus(scope, checkNotNull(links.lockByPayment(scope, payment)).id, PurchaseLinkStatus.EXPIRED)
            }
        }
        fixture.clock.advance(Duration.ofDays(31))
        val renewed = fixture.clock.instant().plus(Duration.ofDays(30))
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val poller = thread {
            runBlocking {
                fixture.audited.write(Actor.System("test"), checkNotNull(Reason.parse("polling"))) { scope ->
                    scope.noChange()
                    links.lockPollState(scope, Marketplace.BUILTBYBIT)
                    holding.countDown()
                    release.await(30, TimeUnit.SECONDS)
                }
            }
        }
        assertTrue(holding.await(30, TimeUnit.SECONDS))
        var result: LinkResult? = null
        val claim = thread { result = link(1L, purchase(PurchaseState.Active(renewed))) }

        claim.join(1_500)
        val waited = claim.isAlive
        release.countDown()
        claim.join(30_000)
        poller.join(30_000)

        assertTrue(waited, "the claim must wait for the poll state held by a poller commit")
        assertIs<LinkResult.Linked>(result)
    }

    @Test
    fun `two members claiming at once cannot both win`() {
        val results = runBlocking {
            listOf(1L, 2L).map { holder -> async(Dispatchers.Default) { linker.link(holder, purchase()) } }.awaitAll()
        }

        assertEquals(1, results.count { it is LinkResult.Linked })
        assertEquals(1, results.count { it == LinkResult.AlreadyClaimed })
        assertEquals(1, licensesOf(1L).size + licensesOf(2L).size)
    }

    @Test
    fun `a blacklisted payment or member is refused and nothing is written`() {
        runBlocking { ChargebackHook(store).chargeback(payment, 9L) }

        assertEquals(LinkResult.Blacklisted(VerificationVerdict.BlacklistedPayment), link(1L))
        assertEquals(LinkResult.Blacklisted(VerificationVerdict.BlacklistedUser), link(9L, purchase(payment = PaymentRef(Marketplace.BUILTBYBIT, "43-7"))))
        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(emptyList(), licensesOf(9L))
        assertEquals(null, runBlocking { links.find(payment) })
    }

    @Test
    fun `a temporary purchase already over and a purchase the marketplace no longer reports give nothing`() {
        val over = purchase(PurchaseState.Active(fixture.clock.instant()))

        assertEquals(LinkResult.Expired, link(1L, over))
        assertEquals(LinkResult.NotActive, link(1L, purchase(PurchaseState.Absent)))
        assertEquals(LinkResult.NotActive, link(1L, purchase(PurchaseState.Ended(EndedKind.REFUNDED))))
        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(null, runBlocking { links.find(payment) })
    }
}
