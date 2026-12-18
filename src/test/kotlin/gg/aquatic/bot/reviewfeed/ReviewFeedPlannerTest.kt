package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.reviews.ArchivedListing
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private suspend fun plan(answer: List<MarketplaceReview>, suppressed: Set<String> = emptySet(), channelId: Long = CHANNEL) =
        planner.plan(provider, listing, product, answer, ArchivedListing(emptySet(), suppressed), channelId)

    private suspend fun seeded() {
        plan(emptyList())
    }

    @Test
    fun `a new review that is suppressed is neither claimed nor posted`() = runTest {
        seeded()

        val writes = plan(listOf(review("3")), suppressed = setOf("3"))

        assertTrue(writes.isEmpty())
        assertTrue(store.rows.values.none { it.reviewRef == "3" })
    }

    @Test
    fun `a posted review that is suppressed is deleted, also when the marketplace no longer lists it`() = runTest {
        seeded()
        plan(listOf(review("3"), review("4"))).forEach { assertIs<FeedWrite.Post>(it) }
        for (ref in listOf("3", "4")) {
            store.markPosted(Marketplace.BUILTBYBIT, ref, CHANNEL, ref.toLong() + 10, "h")
        }

        val writes = plan(listOf(review("3")), suppressed = setOf("3", "4"))

        val deletes = writes.map { assertIs<FeedWrite.Delete>(it) }
        assertEquals(setOf("3" to 13L, "4" to 14L), deletes.map { it.reviewRef to it.messageId }.toSet())
        assertTrue(deletes.all { it.from == FeedState.POSTED })
    }

    @Test
    fun `a suppressed review in another channel and a failed one are left as they are`() = runTest {
        seeded()
        plan(listOf(review("3"), review("4")))
        store.markPosted(Marketplace.BUILTBYBIT, "3", OTHER_CHANNEL, 13L, "h")
        store.markPosted(Marketplace.BUILTBYBIT, "4", CHANNEL, 14L, "h")
        store.setState(Marketplace.BUILTBYBIT, "4", setOf(FeedState.POSTED), FeedState.FAILED)

        val writes = plan(listOf(review("3"), review("4")), suppressed = setOf("3", "4"))

        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a suppressed review whose post may already exist is deleted by its footer`() = runTest {
        seeded()
        plan(listOf(review("5")))

        val delete = plan(listOf(review("5")), suppressed = setOf("5")).single()

        assertIs<FeedWrite.Delete>(delete)
        assertEquals(null, delete.messageId)
        assertEquals(FeedState.PENDING, delete.from)
        assertEquals(FeedState.PENDING, store.row("5").state)
    }

    @Test
    fun `a review restored after its message was deleted is claimed and posted again`() = runTest {
        seeded()
        plan(listOf(review("3")))
        store.markPosted(Marketplace.BUILTBYBIT, "3", CHANNEL, 13L, "h")
        store.setState(Marketplace.BUILTBYBIT, "3", setOf(FeedState.POSTED), FeedState.REMOVED)

        assertTrue(plan(listOf(review("3")), suppressed = setOf("3")).isEmpty())
        val writes = plan(listOf(review("3")))

        assertIs<FeedWrite.Post>(writes.single())
        assertEquals(FeedState.PENDING, store.row("3").state)
    }

    private companion object {
        const val CHANNEL = 900L
        const val OTHER_CHANNEL = 111L
    }
}
