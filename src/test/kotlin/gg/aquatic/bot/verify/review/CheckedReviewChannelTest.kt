package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CheckedReviewChannelTest {
    private class Delegate : ReviewChannel {
        var problems = emptyList<String>()
        val posted = mutableListOf<Long>()
        val flags = mutableListOf<ClaimFlag>()
        val reminders = mutableListOf<Long>()

        override suspend fun problems(): List<String> = problems

        override suspend fun postReview(card: ReviewCard): Long {
            posted += card.reviewId
            return card.reviewId
        }

        override suspend fun postFlag(flag: ClaimFlag) {
            flags += flag
        }

        override suspend fun postReminder(reviewId: Long) {
            reminders += reviewId
        }

        override suspend fun markDecided(messageId: Long, text: String) = Unit
    }

    private val delegate = Delegate()
    private val channel = CheckedReviewChannel(delegate)
    private val proof = Proof("proof.png", "image/png", 10, "https://cdn.discordapp.com/attachments/1/2/proof.png")
    private val card = ReviewCard(5L, 1L, Marketplace.BUILTBYBIT, "Crates", null, null, proof)
    private val flag = ClaimFlag(Marketplace.BUILTBYBIT, "42-7", 2L, 1L)

    @Test
    fun `a channel opened to everyone after the first check takes no card and no flag`() = runTest {
        assertEquals(emptyList(), channel.problems())
        delegate.problems = listOf("@everyone can view the review channel")

        assertFailsWith<ReviewChannelUnavailable> { channel.postReview(card) }
        assertFailsWith<ReviewChannelUnavailable> { channel.postFlag(flag) }
        assertFailsWith<ReviewChannelUnavailable> { channel.postReminder(5L) }

        assertEquals(emptyList(), delegate.posted)
        assertEquals(emptyList(), delegate.flags)
        assertEquals(emptyList(), delegate.reminders)
    }

    @Test
    fun `a channel that is fixed later takes posts again without a restart`() = runTest {
        delegate.problems = listOf("missing MESSAGE_SEND on the review channel")
        assertEquals(1, channel.problems().size)

        delegate.problems = emptyList()

        assertEquals(5L, channel.postReview(card))
        channel.postFlag(flag)
        channel.postReminder(5L)
        assertEquals(listOf(5L), delegate.reminders)
        assertEquals(listOf(flag), delegate.flags)
        assertEquals(emptyList(), channel.problems())
    }
}
