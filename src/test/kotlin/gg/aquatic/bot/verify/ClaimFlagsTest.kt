package gg.aquatic.bot.verify

import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.verify.review.ClaimFlag
import gg.aquatic.bot.verify.review.ReviewCard
import gg.aquatic.bot.verify.review.ReviewChannel
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals

class ClaimFlagsTest {
    private class RecordingChannel : ReviewChannel {
        val flags = mutableListOf<ClaimFlag>()

        override suspend fun problems(): List<String> = emptyList()

        override suspend fun postReview(card: ReviewCard): Long = 1L

        override suspend fun postFlag(flag: ClaimFlag) {
            flags += flag
        }

        override suspend fun postReminder(reviewId: Long) = error("unexpected reminder")

        override suspend fun markDecided(messageId: Long, text: String) = Unit
    }

    private val audited = mockk<AuditedTransactions>()
    private val channel = RecordingChannel()
    private val flags = ClaimFlags(audited, channel, Clock.systemUTC(), MemberOperations())
    private val payment = PaymentRef(Marketplace.BUILTBYBIT, "42-7")

    @Test
    fun `a database failure withholds the flag because the payment could have been erased`() = runTest {
        coEvery { audited.write<Any?>(any(), any(), any()) } throws IllegalStateException("database is down")

        flags.conflict(payment, 2L, 1L, 5L, claimantSubject = 72L)

        assertEquals(emptyList(), channel.flags)
    }
}
