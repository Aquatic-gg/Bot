package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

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
}
