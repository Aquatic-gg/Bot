package gg.aquatic.bot.punishment

import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VerificationGuardTest {
    private class FakeBlacklist(
        val users: Set<Pair<Long, Long?>> = emptySet(),
        val payments: Set<PaymentRef> = emptySet(),
    ) : Blacklist {
        override suspend fun blocks(userId: Long, productId: Long?) =
            users.any { (user, product) -> user == userId && (product == null || productId == null || product == productId) }

        override suspend fun blocks(payment: PaymentRef) = payment in payments
    }

    private val payment = PaymentRef(Marketplace.BUILTBYBIT, "pay-1")

    @Test
    fun `a clean member with a clean payment is allowed`() = runTest {
        assertEquals(VerificationVerdict.Allowed, VerificationGuard(FakeBlacklist()).check(1, payment))
    }

    @Test
    fun `a blacklisted member is refused with any payment`() = runTest {
        val guard = VerificationGuard(FakeBlacklist(users = setOf(1L to null)))

        assertEquals(VerificationVerdict.BlacklistedUser, guard.check(1, payment))
        assertEquals(VerificationVerdict.BlacklistedUser, guard.check(1, PaymentRef(Marketplace.POLYMART, "other")))
        assertEquals(VerificationVerdict.Allowed, guard.check(2, payment))
    }

    @Test
    fun `a blacklisted payment is refused whoever presents it`() = runTest {
        val guard = VerificationGuard(FakeBlacklist(payments = setOf(payment)))

        assertEquals(VerificationVerdict.BlacklistedPayment, guard.check(1, payment))
        assertEquals(VerificationVerdict.BlacklistedPayment, guard.check(2, payment))
        assertEquals(VerificationVerdict.Allowed, guard.check(1, PaymentRef(Marketplace.SPIGOTMC, "pay-1")))
    }

    @Test
    fun `a blacklist of one product refuses that product, and any product when none is named`() = runTest {
        val guard = VerificationGuard(FakeBlacklist(users = setOf(1L to 10L)))

        assertEquals(VerificationVerdict.BlacklistedUser, guard.check(1, payment, productId = 10))
        assertEquals(VerificationVerdict.Allowed, guard.check(1, payment, productId = 11))
        assertEquals(VerificationVerdict.BlacklistedUser, guard.check(1, payment))
    }

    @Test
    fun `a payment reference is 1 to 64 letters, digits, underscores and dashes`() {
        listOf("a", "A-b_9", "x".repeat(64)).forEach { assertNotNull(PaymentRef.parse(Marketplace.BUILTBYBIT, it), it) }
        listOf("", "x".repeat(65), "a b", "a;b", "a\n", "../x", "é").forEach { assertNull(PaymentRef.parse(Marketplace.BUILTBYBIT, it), it) }
    }
}
