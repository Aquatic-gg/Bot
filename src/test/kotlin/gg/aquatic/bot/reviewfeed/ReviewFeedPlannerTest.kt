package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ReviewFeedPlannerTest {
    private val store = InMemoryReviewFeedStore(MutableClock())
    private val planner = ReviewFeedPlanner(store)
    private val provider = FakeReviewProvider()
    private val listing = ListingRef(1L, "100")
    private val product = Product(
        1L, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE, OffsetDateTime.MIN, OffsetDateTime.MIN,
        listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.100/", 500, ListingCurrency.USD)),
    )

    private fun review(ref: String) = MarketplaceReview(ref, "100", "7", 5, "great", Instant.ofEpochSecond(ref.toLong()))

    private suspend fun plan(answer: List<MarketplaceReview>, badged: Set<String> = emptySet(), channelId: Long = CHANNEL) =
        planner.plan(provider, listing, product, answer, badged, channelId)

    private suspend fun seeded() {
        plan(emptyList())
    }

    @Test
    fun `a new review of a badged reviewer is posted with the buyer badge`() = runTest {
        seeded()

        val post = assertIs<FeedWrite.Post>(plan(listOf(review("3")), badged = setOf("7")).single())

        assertTrue(post.card.verifiedBuyer)
        assertEquals(FeedState.PENDING, store.row("3").state)
    }

    @Test
    fun `a new review of a reviewer without the badge is posted without it`() = runTest {
        seeded()

        val post = assertIs<FeedWrite.Post>(plan(listOf(review("3"))).single())

        assertFalse(post.card.verifiedBuyer)
    }

    @Test
    fun `a posted review in another channel is left as it is`() = runTest {
        seeded()
        plan(listOf(review("3")))
        store.markPosted(Marketplace.BUILTBYBIT, "3", OTHER_CHANNEL, 13L, "h")

        assertTrue(plan(listOf(review("3")), badged = setOf("7")).isEmpty())
    }

    private companion object {
        const val CHANNEL = 900L
        const val OTHER_CHANNEL = 111L
    }
}
