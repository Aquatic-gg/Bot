package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.reviews.InMemoryReviewStore
import gg.aquatic.bot.reviews.ReviewArchive
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewFeedServiceTest {
    private val clock = MutableClock()
    private val store = InMemoryReviewFeedStore(clock)
    private val channel = FakeReviewFeedChannel()
    private val provider = FakeReviewProvider()
    private val buyers = mutableSetOf<String>()
    private var now = 0L
    private val product = Product(
        1L, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE, OffsetDateTime.MIN, OffsetDateTime.MIN,
        listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.100/", 500, ListingCurrency.USD)),
    )
    private val reviewStore = InMemoryReviewStore()
    private val archive = ReviewArchive(reviewStore, BuyerBadgeSource { _, _, reviewers, _ -> reviewers.filter { it in buyers }.toSet() })
    private val service = ReviewFeedService(
        listOf(provider),
        { listOf(product) },
        archive,
        ReviewFeedService.Feed(
            channel,
            ReviewFeedPlanner(store, clock = clock),
            FeedWriter(store, channel, RoleChangeLimiter(4, 5_000, { now }, { now += it })),
        ),
    )

    private fun review(ref: String, text: String = "great", reviewer: String = "7", at: Long = ref.toLong()) =
        MarketplaceReview(ref, "100", reviewer, 5, text, Instant.ofEpochSecond(at))

    private fun lists(vararg reviews: MarketplaceReview) {
        provider.answer = ProviderResult.Ok(reviews.toList())
    }

    private fun footer(ref: String) = ReviewFeedCard.footer(Marketplace.BUILTBYBIT, ref)

    private suspend fun seededWith(vararg reviews: MarketplaceReview) {
        lists(*reviews)
        service.pass()
    }

    @Test
    fun `the first pass of a listing posts nothing and a later one posts only what is new`() = runTest {
        seededWith(review("1"), review("2"))
        assertEquals(0, channel.sends)

        lists(review("1"), review("2"), review("3"))
        service.pass()

        assertEquals(1, channel.sends)
        assertEquals(listOf(footer("3")), channel.messages.values.map { it.footer })
    }

    @Test
    fun `a new review is posted once however many passes follow`() = runTest {
        seededWith()
        lists(review("3"))

        service.pass()
        service.pass()
        service.pass()

        assertEquals(1, channel.sends)
        assertEquals(FeedState.POSTED, store.row("3").state)
    }

    @Test
    fun `a review claimed in this pass does not read the channel history`() = runTest {
        seededWith()
        channel.failReads = true
        lists(review("3"))

        service.pass()

        assertEquals(1, channel.sends)
    }

    @Test
    fun `a pending review whose message is already in the channel is adopted, not sent again`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        val planted = channel.plant(ReviewFeedCard("t", "d", false, footer("3"), null))
        lists(review("3"))

        service.pass()

        assertEquals(0, channel.sends)
        assertEquals(FeedState.POSTED, store.row("3").state)
        assertEquals(planted, store.row("3").messageId)
    }

    @Test
    fun `an adopted message is brought to the current card on the next pass`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        val planted = channel.plant(ReviewFeedCard("old", "old text", false, footer("3"), null))
        lists(review("3", text = "new text"))

        service.pass()
        service.pass()

        assertEquals("new text", channel.messages.getValue(planted).description)
        assertEquals(1, channel.edits)
    }

    @Test
    fun `a pending review with no message in the channel is posted`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        channel.plant(ReviewFeedCard("t", "d", false, footer("9"), null))
        lists(review("3"))

        service.pass()

        assertEquals(1, channel.sends)
        assertEquals(FeedState.POSTED, store.row("3").state)
    }

    @Test
    fun `a changed text edits the same message instead of posting another`() = runTest {
        seededWith()
        lists(review("3", text = "good"))
        service.pass()

        lists(review("3", text = "good, and the update fixed my issue"))
        service.pass()
        service.pass()

        assertEquals(1, channel.sends)
        assertEquals(1, channel.edits)
        assertEquals("good, and the update fixed my issue", channel.messages.values.single().description)
    }

    @Test
    fun `a badge gained later edits the message`() = runTest {
        seededWith()
        lists(review("3"))
        service.pass()
        assertEquals(false, channel.messages.values.single().verifiedBuyer)

        buyers += "7"
        service.pass()

        assertEquals(true, channel.messages.values.single().verifiedBuyer)
        assertEquals(1, channel.edits)
    }

    @Test
    fun `a badge lost later is taken off the message`() = runTest {
        seededWith()
        buyers += "7"
        lists(review("3"))
        service.pass()

        buyers.clear()
        service.pass()

        assertEquals(false, channel.messages.values.single().verifiedBuyer)
    }

    @Test
    fun `a review missing from one answer keeps its message`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()

        lists(review("4"))
        service.pass()

        assertEquals(2, channel.messages.size)
        assertEquals(0, channel.deletes)
    }

    @Test
    fun `a review missing from two answers in a row has its message deleted`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()

        lists(review("4"))
        service.pass()
        service.pass()

        assertEquals(listOf(footer("4")), channel.messages.values.map { it.footer })
        assertEquals(FeedState.REMOVED, store.row("3").state)
    }

    @Test
    fun `a review removed after a crash between post and store has its message deleted too`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        channel.plant(ReviewFeedCard("t", "d", false, footer("3"), null))
        val other = channel.plant(ReviewFeedCard("t", "d", false, footer("9"), null))
        lists()

        service.pass()
        service.pass()

        assertEquals(listOf(other), channel.messages.keys.toList())
        assertEquals(FeedState.REMOVED, store.row("3").state)
    }

    @Test
    fun `a claimed review with no message anywhere is removed without a delete`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        lists()

        service.pass()
        service.pass()

        assertEquals(0, channel.deletes)
        assertEquals(FeedState.REMOVED, store.row("3").state)
    }

    @Test
    fun `a claimed review is not removed while the channel history cannot be read`() = runTest {
        seededWith()
        store.claim(Marketplace.BUILTBYBIT, ListingRef(1L, "100"), "3")
        val planted = channel.plant(ReviewFeedCard("t", "d", false, footer("3"), null))
        channel.failReads = true
        lists()

        service.pass()
        service.pass()
        assertEquals(FeedState.PENDING, store.row("3").state)

        channel.failReads = false
        service.pass()

        assertTrue(planted !in channel.messages)
        assertEquals(FeedState.REMOVED, store.row("3").state)
    }

    @Test
    fun `a miss followed by a sighting does not add up with a later miss`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()

        lists(review("4"))
        service.pass()
        lists(review("3"), review("4"))
        service.pass()
        lists(review("4"))
        service.pass()

        assertEquals(2, channel.messages.size)
    }

    @Test
    fun `an answer that lists none of two posted reviews removes nothing however often it comes`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()

        lists()
        repeat(3) { service.pass() }

        assertEquals(2, channel.messages.size)
        assertEquals(0, channel.deletes)
        assertEquals(0, store.row("3").misses)
    }

    @Test
    fun `an answer that lists none of one posted review is a removal like any other`() = runTest {
        seededWith()
        lists(review("3"))
        service.pass()

        lists()
        service.pass()
        service.pass()

        assertEquals(0, channel.messages.size)
    }

    @Test
    fun `a removed review that the marketplace lists again is posted again`() = runTest {
        seededWith()
        lists(review("3"))
        service.pass()
        lists()
        service.pass()
        service.pass()

        lists(review("3"))
        service.pass()

        assertEquals(2, channel.sends)
        assertEquals(FeedState.POSTED, store.row("3").state)
    }

    @Test
    fun `a message staff deleted is hidden when the review changes and never posted again`() = runTest {
        seededWith()
        lists(review("3", text = "good"))
        service.pass()
        channel.messages.clear()

        lists(review("3", text = "good, edited"))
        service.pass()
        service.pass()

        assertEquals(FeedState.HIDDEN, store.row("3").state)
        assertEquals(1, channel.sends)
        assertEquals(0, channel.messages.size)
    }

    @Test
    fun `a hidden review stays hidden when the marketplace drops it and lists it again`() = runTest {
        seededWith()
        lists(review("3", text = "good"))
        service.pass()
        channel.messages.clear()
        lists(review("3", text = "edited"))
        service.pass()

        lists()
        repeat(3) { service.pass() }
        lists(review("3", text = "edited"))
        service.pass()

        assertEquals(FeedState.HIDDEN, store.row("3").state)
        assertEquals(1, channel.sends)
    }

    @Test
    fun `an answer that is not complete changes nothing, however often it comes`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()

        for (answer in listOf(ProviderResult.Failed("down"), ProviderResult.Failed("odd", unreadable = true), ProviderResult.RateLimited(Duration.ofMinutes(5)), ProviderResult.InvalidClaim)) {
            provider.answer = answer
            repeat(3) { service.pass() }
        }
        lists(review("3"), review("4"))
        service.pass()

        assertEquals(2, channel.messages.size)
        assertEquals(0, store.row("3").misses)
        assertEquals(0, channel.deletes)
    }

    @Test
    fun `thirty writes go out in a pass at four per five seconds and the rest waits for the next pass`() = runTest {
        seededWith()
        lists(*(1..31).map { review(it.toString()) }.toTypedArray())

        service.pass()

        assertEquals(30, channel.sends)
        assertEquals(FeedState.PENDING, store.row("31").state)
        assertTrue(now >= 7 * 5_000, "30 writes at 4 per 5 s must span seven full windows, took $now ms")

        service.pass()

        assertEquals(31, channel.sends)
        assertEquals(FeedState.POSTED, store.row("31").state)
    }

    @Test
    fun `reviews are posted oldest first`() = runTest {
        seededWith()
        lists(review("5", at = 300), review("6", at = 100), review("7", at = 200))

        service.pass()

        assertEquals(listOf(footer("6"), footer("7"), footer("5")), channel.messages.values.map { it.footer })
    }

    @Test
    fun `a channel with problems pauses the feed but the archive still gets the answer`() = runTest {
        seededWith()
        lists(review("3"))
        channel.problems = listOf("missing permission")

        service.pass()

        assertEquals(0, channel.sends)
        assertTrue(store.rows.values.none { it.reviewRef == "3" })
        assertEquals(setOf("3"), reviewStore.recorded.keys.map { it.second }.toSet())

        channel.problems = emptyList()
        service.pass()

        assertEquals(1, channel.sends)
    }

    @Test
    fun `without a feed the reviews are collected and nothing is sent or remembered by the feed`() = runTest {
        val collecting = ReviewFeedService(listOf(provider), { listOf(product) }, archive)
        lists(review("1"), review("2"))

        collecting.pass()

        assertEquals(setOf("1", "2"), reviewStore.recorded.keys.map { it.second }.toSet())
        assertEquals(0, channel.sends)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `a listing that could not be archived is not fed until it can be`() = runTest {
        seededWith()
        lists(review("3"))
        reviewStore.failRecords = true

        service.pass()

        assertEquals(0, channel.sends)
        reviewStore.failRecords = false
        service.pass()
        assertEquals(1, channel.sends)
    }

    @Test
    fun `a review staff hid is deleted from the channel and posted again once restored`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()
        assertEquals(2, channel.messages.size)

        reviewStore.suppressedRefs += "3"
        service.pass()

        assertEquals(FeedState.REMOVED, store.row("3").state)
        assertEquals(listOf(footer("4")), channel.messages.values.map { it.footer })

        reviewStore.suppressedRefs.clear()
        service.pass()

        assertEquals(FeedState.POSTED, store.row("3").state)
        assertEquals(setOf(footer("3"), footer("4")), channel.messages.values.map { it.footer }.toSet())
    }

    @Test
    fun `five failed attempts start a fresh 24 hour delay every time`() = runTest {
        seededWith()
        lists(review("3"))
        channel.failSends = 10

        for (cycle in 1..2) {
            repeat(5) { service.pass() }
            clock.advance(Duration.ofHours(24).minusMillis(1))
            service.pass()
            assertEquals(FeedState.FAILED, store.row("3").state)
            assertEquals(5 * cycle, channel.sends)
            clock.advance(Duration.ofMillis(1))
        }
        service.pass()
        assertEquals(11, channel.sends)
        assertEquals(FeedState.POSTED, store.row("3").state)
    }

    @Test
    fun `a failed post waits for a new sighting and readable history before adopting a delivered message`() = runTest {
        seededWith(review("1"))
        lists(review("1"), review("3"))
        channel.failSends = 5
        repeat(5) { service.pass() }
        val planted = channel.plant(ReviewFeedCard("t", "d", false, footer("3"), null))
        clock.advance(Duration.ofDays(2))
        lists(review("1"))
        service.pass()

        assertEquals(FeedState.FAILED, store.row("3").state)
        lists(review("1"), review("3"))
        channel.failReads = true
        service.pass()
        assertEquals(FeedState.PENDING, store.row("3").state)
        assertEquals(0, store.row("3").attempts)
        channel.failReads = false
        service.pass()
        assertEquals(planted, store.row("3").messageId)
        assertEquals(FeedState.SEEDED, store.row("1").state)
        assertEquals(5, channel.sends)
    }

    @Test
    fun `a failed post does not stop the next review of the same pass`() = runTest {
        seededWith()
        lists(review("3", at = 1), review("4", at = 2))
        channel.failSends = 1

        service.pass()

        assertEquals(FeedState.PENDING, store.row("3").state)
        assertEquals(FeedState.POSTED, store.row("4").state)
    }

    @Test
    fun `an archived product is not mirrored`() = runTest {
        val archived = ReviewFeedService(
            listOf(provider),
            { listOf(product.copy(status = ProductStatus.ARCHIVED)) },
            archive,
            ReviewFeedService.Feed(channel, ReviewFeedPlanner(store), FeedWriter(store, channel)),
        )

        archived.pass()

        assertEquals(0, provider.asked)
    }

    @Test
    fun `a seeded review that goes missing twice and is listed again is not posted`() = runTest {
        seededWith(review("1"), review("2"))

        lists(review("2"))
        repeat(3) { service.pass() }
        lists(review("1"), review("2"))
        service.pass()

        assertEquals(0, channel.sends)
        assertEquals(FeedState.SEEDED, store.row("1").state)
        assertEquals(0, store.row("1").misses)
    }

    @Test
    fun `an answer that lists none of two seeded reviews removes nothing and posts nothing`() = runTest {
        seededWith(review("1"), review("2"))

        lists()
        repeat(3) { service.pass() }
        lists(review("1"), review("2"))
        service.pass()

        assertEquals(0, channel.sends)
        assertEquals(setOf(FeedState.SEEDED), store.rows.values.map { it.state }.toSet())
    }

    @Test
    fun `two products on one resource are asked once per pass and their reviews posted once`() = runTest {
        val twin = product.copy(id = 2L, slug = "crates-twin", name = "Crates Twin")
        val shared = ReviewFeedService(
            listOf(provider),
            { listOf(twin, product) },
            archive,
            ReviewFeedService.Feed(channel, ReviewFeedPlanner(store), FeedWriter(store, channel, RoleChangeLimiter(4, 5_000, { now }, { now += it }))),
        )
        lists()
        shared.pass()
        lists(review("3"))
        val askedBefore = provider.asked

        repeat(3) { shared.pass() }

        assertEquals(3, provider.asked - askedBefore)
        assertEquals(1, channel.sends)
        assertEquals(1L, store.row("3").productId)
        assertFalse(channel.messages.values.single().title.contains("Twin"))
        assertEquals(0, store.row("3").misses)
    }

    @Test
    fun `a message in another channel is neither edited nor deleted`() = runTest {
        seededWith()
        lists(review("3", text = "good"), review("4"))
        service.pass()
        for (entry in store.rows.values.toList()) store.rows[entry.marketplace to entry.reviewRef] = entry.copy(channelId = 111L)

        lists(review("3", text = "good, edited"))
        repeat(3) { service.pass() }

        assertEquals(0, channel.edits)
        assertEquals(0, channel.deletes)
        assertEquals(FeedState.REMOVED, store.row("4").state)
        assertEquals(FeedState.POSTED, store.row("3").state)
        assertEquals(2, channel.messages.size)
    }

    @Test
    fun `a removed review whose message staff already deleted is hidden, not removed`() = runTest {
        seededWith()
        lists(review("3"), review("4"))
        service.pass()
        channel.messages.remove(store.row("3").messageId)

        lists(review("4"))
        repeat(2) { service.pass() }
        lists(review("3"), review("4"))
        service.pass()

        assertEquals(FeedState.HIDDEN, store.row("3").state)
        assertEquals(2, channel.sends)
    }
}
