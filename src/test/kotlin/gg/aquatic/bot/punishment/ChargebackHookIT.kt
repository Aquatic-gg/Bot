package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class ChargebackHookIT {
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
    private val hook = ChargebackHook(store)
    private val guard = VerificationGuard(store)
    private val payment = PaymentRef(Marketplace.BUILTBYBIT, "pay-1")
    private val holder = 1000L

    private fun punishments(): Int = runBlocking { fixture.database.transaction { PunishmentTable.selectAll().count().toInt() } }

    @Test
    fun `a chargeback blacklists the holder and the payment, and a repeat changes nothing`() {
        assertIs<PunishResult.Created>(runBlocking { hook.chargeback(payment, holder) })

        assertEquals(PunishResult.PaymentKnown, runBlocking { hook.chargeback(payment, holder) })
        assertEquals(PunishResult.PaymentKnown, runBlocking { hook.chargeback(payment, holder + 1) })
        assertEquals(1, punishments())
        assertEquals(VerificationVerdict.BlacklistedUser, runBlocking { guard.check(holder, PaymentRef(Marketplace.POLYMART, "x")) })
        assertEquals(VerificationVerdict.BlacklistedPayment, runBlocking { guard.check(holder + 5, payment) })
        assertEquals(VerificationVerdict.Allowed, runBlocking { guard.check(holder + 5, PaymentRef(Marketplace.SPIGOTMC, "pay-1")) })
    }

    @Test
    fun `the chargeback is audited as the chargeback system actor`() {
        runBlocking { hook.chargeback(payment, holder) }

        val sources = runBlocking {
            fixture.database.transaction {
                AuditTable.selectAll().where { AuditTable.action eq "punishment.create" }.map { it[AuditTable.actorSource] }
            }
        }
        assertEquals(listOf("chargeback"), sources)
    }

    @Test
    fun `a pardon frees the payment and the member`() {
        val id = assertIs<PunishResult.Created>(runBlocking { hook.chargeback(payment, holder) }).punishment.id

        runBlocking { store.pardon(Actor.Staff(111L), checkNotNull(Reason.parse("appeal accepted")), id) }

        assertEquals(VerificationVerdict.Allowed, runBlocking { guard.check(holder, payment) })
    }

    @Test
    fun `a blacklist by staff with a payment blocks that payment for other members`() {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("shared account"))
        runBlocking { store.create(staff, reason, PunishmentRequest(holder, PunishmentType.BLACKLIST, payment = payment)) }

        assertEquals(VerificationVerdict.BlacklistedPayment, runBlocking { guard.check(holder + 1, payment) })
    }

    @Test
    fun `a payment named by two blacklists stays blocked until both are pardoned`() {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("shared account"))
        val first = assertIs<PunishResult.Created>(runBlocking { store.create(staff, reason, PunishmentRequest(holder, PunishmentType.BLACKLIST, payment = payment)) })
        val second = assertIs<PunishResult.Created>(runBlocking { store.create(staff, reason, PunishmentRequest(holder + 1, PunishmentType.BLACKLIST, payment = payment)) })

        runBlocking { store.pardon(staff, reason, first.punishment.id) }
        assertEquals(VerificationVerdict.BlacklistedPayment, runBlocking { guard.check(holder + 5, payment) })

        runBlocking { store.pardon(staff, reason, second.punishment.id) }
        assertEquals(VerificationVerdict.Allowed, runBlocking { guard.check(holder + 5, payment) })
    }

    @Test
    fun `a chargeback for an already blacklisted member still blacklists the new payment`() {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("abuse"))
        val existing = assertIs<PunishResult.Created>(runBlocking { store.create(staff, reason, PunishmentRequest(holder, PunishmentType.BLACKLIST)) }).punishment.id

        assertEquals(PunishResult.PaymentAdded(existing), runBlocking { hook.chargeback(payment, holder) })

        assertEquals(1, punishments())
        assertEquals(VerificationVerdict.BlacklistedPayment, runBlocking { guard.check(holder + 5, payment) })
        assertEquals(PunishResult.PaymentKnown, runBlocking { hook.chargeback(payment, holder) })
        runBlocking { store.pardon(staff, reason, existing) }
        assertEquals(VerificationVerdict.Allowed, runBlocking { guard.check(holder + 5, payment) })
    }

    @Test
    fun `the audit rows hold no payment reference`() {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("abuse"))
        runBlocking { hook.chargeback(payment, holder) }
        runBlocking { store.create(staff, reason, PunishmentRequest(holder + 1, PunishmentType.BLACKLIST)) }
        runBlocking { hook.chargeback(PaymentRef(Marketplace.POLYMART, "pay-2"), holder + 1) }

        val states = runBlocking {
            fixture.database.transaction {
                AuditTable.selectAll().map { listOf(it[AuditTable.beforeState], it[AuditTable.afterState]).joinToString(" ") }
            }
        }
        assertTrue(states.isNotEmpty())
        assertTrue(states.none { "pay-1" in it || "pay-2" in it }, states.toString())
    }

    @Test
    fun `concurrent chargebacks for one payment write one punishment and never fail`() {
        repeat(5) { round ->
            val reported = PaymentRef(Marketplace.BUILTBYBIT, "race-$round")
            val results = runBlocking {
                List(4) { index -> async(Dispatchers.IO) { hook.chargeback(reported, holder + 100L * round + index) } }.awaitAll()
            }

            assertEquals(1, results.count { it is PunishResult.Created }, results.toString())
            assertEquals(3, results.count { it == PunishResult.PaymentKnown }, results.toString())
        }
        assertEquals(5, punishments())
    }

    @Test
    fun `a pardon waits for the member's lock, so a chargeback never leaves a payment on an ended blacklist`() = runBlocking {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("abuse"))
        val existing = assertIs<PunishResult.Created>(store.create(staff, reason, PunishmentRequest(holder, PunishmentType.BLACKLIST))).punishment.id
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val chargeback = async(Dispatchers.IO) {
            fixture.audited.write(staff, reason) { scope ->
                scope.tx.exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(160) to "punishment_user:$holder")) { it.next() }
                scope.noChange()
                locked.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
            }
        }
        assertTrue(locked.await(10, TimeUnit.SECONDS))

        val pardon = async(Dispatchers.IO) { store.pardon(staff, reason, existing) }
        fixture.awaitLockWait()
        val report = async(Dispatchers.IO) { hook.chargeback(payment, holder) }
        release.countDown()
        chargeback.await()
        val results = listOf(pardon.await(), report.await())

        assertTrue(results.any { it is PunishResult.Pardoned }, results.toString())
        assertEquals(0, paymentsOnEndedBlacklists(), results.toString())
    }

    private fun paymentsOnEndedBlacklists(): Int = runBlocking {
        fixture.database.transaction {
            (BlacklistedPaymentTable innerJoin PunishmentTable).selectAll().where { PunishmentTable.endedAt.isNotNull() }.count().toInt()
        }
    }

    @Test
    fun `concurrent punishments of one member and type write one row`() {
        val staff = Actor.Staff(111L)
        val reason = checkNotNull(Reason.parse("abuse"))
        val results = runBlocking {
            List(4) { async(Dispatchers.IO) { store.create(staff, reason, PunishmentRequest(holder, PunishmentType.BLACKLIST)) } }.awaitAll()
        }

        assertEquals(1, results.count { it is PunishResult.Created }, results.toString())
        assertEquals(3, results.count { it is PunishResult.AlreadyActive }, results.toString())
        assertEquals(1, punishments())
    }
}
