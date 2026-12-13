package gg.aquatic.bot.marketplace

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class PurchaseLinksIT {
    private val fixture = ExpiryFixture()
    private val links = PurchaseLinks(fixture.database)
    private val system = Actor.System("marketplace")
    private val reason = checkNotNull(Reason.parse("marketplace purchase"))
    private val product = fixture.product()

    private fun payment(reference: String) = PaymentRef(Marketplace.BUILTBYBIT, reference)

    private fun link(reference: String, holder: Long, buyer: String = "7"): PurchaseInsert {
        val license = fixture.license(product, holder, null)
        return store(payment(reference), buyer, license.id)
    }

    private fun store(payment: PaymentRef, buyer: String, licenseId: Long): PurchaseInsert = runBlocking {
        fixture.audited.write(system, reason) { scope ->
            links.insert(scope, payment, buyer, product, licenseId, null).also { scope.noChange() }
        }
    }

    private fun inserted(result: PurchaseInsert) = assertIs<PurchaseInsert.Inserted>(result).record

    private fun status(id: Long, status: PurchaseLinkStatus) = runBlocking {
        fixture.audited.write(system, reason) { scope -> links.setStatus(scope, id, status).also { scope.noChange() } }
    }

    @Test
    fun `a payment links to one license and a second claim names the first`() {
        val first = inserted(link("100-7", holder = 1L))

        val second = link("100-7", holder = 2L, buyer = "8")

        assertEquals(PurchaseInsert.AlreadyClaimed(first.licenseId), second)
        assertEquals(first, runBlocking { links.find(payment("100-7")) })
    }

    @Test
    fun `a license cannot hold a second purchase`() {
        val first = inserted(link("100-7", holder = 1L))

        assertFailsWith<IllegalStateException> { store(payment("100-8"), "8", first.licenseId) }
    }

    @Test
    fun `a batch continues after the cursor in id order, holds only active purchases and stops at the limit`() {
        val ids = (1..5).map { inserted(link("100-$it", holder = it.toLong())).id }
        status(ids[1], PurchaseLinkStatus.EXPIRED)
        val other = fixture.license(product, 50L, null)
        runBlocking {
            fixture.audited.write(system, reason) { scope ->
                links.insert(scope, PaymentRef(Marketplace.SPIGOTMC, "txn1"), "x", product, other.id, null).also { scope.noChange() }
            }
        }

        val firstBatch = runBlocking { links.batchAfter(Marketplace.BUILTBYBIT, 0L, 2) }
        val secondBatch = runBlocking { links.batchAfter(Marketplace.BUILTBYBIT, firstBatch.last().id, 2) }
        val thirdBatch = runBlocking { links.batchAfter(Marketplace.BUILTBYBIT, secondBatch.last().id, 2) }

        assertEquals(listOf(ids[0], ids[2]), firstBatch.map { it.id })
        assertEquals(listOf(ids[3], ids[4]), secondBatch.map { it.id })
        assertEquals(emptyList(), thirdBatch)
    }

    @Test
    fun `a buyer is verified while the purchase is active or ended by expiry, never after a refund`() {
        val record = inserted(link("100-7", holder = 1L))
        fun verified(buyer: String = "7", productId: Long = product) =
            runBlocking { links.isVerifiedBuyer(Marketplace.BUILTBYBIT, buyer, productId) }

        assertTrue(verified())
        status(record.id, PurchaseLinkStatus.EXPIRED)
        assertTrue(verified())
        status(record.id, PurchaseLinkStatus.REFUNDED)
        assertFalse(verified())
        assertFalse(runBlocking { links.isVerifiedBuyer(Marketplace.SPIGOTMC, "7", product) })
    }

    @Test
    fun `a refunded purchase is pending until its blacklist is marked`() {
        val record = inserted(link("100-7", holder = 1L))
        status(record.id, PurchaseLinkStatus.REFUNDED)

        assertEquals(listOf(record.id), runBlocking { links.pendingBlacklist(Marketplace.BUILTBYBIT, 20) }.map { it.id })
        runBlocking { fixture.audited.write(system, reason) { scope -> links.markBlacklisted(scope, record.id, Instant.parse("2026-01-01T00:00:00Z")).also { scope.noChange() } } }

        assertEquals(emptyList(), runBlocking { links.pendingBlacklist(Marketplace.BUILTBYBIT, 20) })
    }

    @Test
    fun `the claimant of a payment is the holder of its license, and nobody for a payment not linked`() {
        link("100-7", holder = 1234L)

        assertEquals(1234L, runBlocking { links.claimantOf(payment("100-7")) })
        assertNull(runBlocking { links.claimantOf(payment("100-8")) })
    }

    @Test
    fun `a locked payment keeps another transaction from locking the same payment, and not another one`() {
        fun tryLock(reference: String): Boolean = runBlocking {
            fixture.database.transaction {
                val key = "marketplace_purchase:BUILTBYBIT:$reference"
                var got = false
                exec("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(160) to key)) { got = it.next() && it.getBoolean(1) }
                got
            }
        }

        runBlocking {
            fixture.audited.write(system, reason) { scope ->
                links.lockPayment(scope, payment("100-7"))
                scope.noChange()
                assertFalse(tryLock("100-7"))
                assertTrue(tryLock("100-8"))
            }
        }
        assertTrue(tryLock("100-7"))
    }

    @Test
    fun `the poll state starts empty, is created on the first lock and keeps the cursor and the pause`() {
        assertEquals(PollState(0L, null), runBlocking { links.pollState(Marketplace.BUILTBYBIT) })
        val until = Instant.parse("2026-01-01T00:00:00Z")

        runBlocking {
            fixture.audited.write(system, reason) { scope ->
                assertEquals(PollState(0L, null), links.lockPollState(scope, Marketplace.BUILTBYBIT))
                links.setCursor(scope, Marketplace.BUILTBYBIT, 42L)
                links.pauseUntil(scope, Marketplace.BUILTBYBIT, until)
                scope.noChange()
            }
        }

        assertEquals(PollState(42L, until), runBlocking { links.pollState(Marketplace.BUILTBYBIT) })
    }
}
