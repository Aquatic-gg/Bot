package gg.aquatic.bot.reviewfeed.store

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class DatabaseReviewFeedStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseReviewFeedStore(database)
    private val market = Marketplace.BUILTBYBIT
    private val hash = "a".repeat(64)

    private fun listing(slug: String, external: String = "42"): ListingRef = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, null, null)).value
        val result = ProductService(AuditedTransactions(database)).create(Actor.Staff(111L), checkNotNull(Reason.parse("because tests")), input)
        ListingRef(assertIs<ProductResult.Ok<Product>>(result).value.id, external)
    }

    private fun stateOf(listing: ListingRef, ref: String) = runBlocking { store.entriesOf(market, listing).single { it.reviewRef == ref }.state }

    @Test
    fun `a review claimed twice is won once, also by concurrent passes`() = runBlocking {
        val listing = listing("feed-claim")

        val results = (1..12).map { async(Dispatchers.IO) { store.claim(market, listing, "100") } }.awaitAll()

        assertEquals(1, results.count { it })
        assertEquals(FeedState.PENDING, stateOf(listing, "100"))
    }

    @Test
    fun `a restarted feed reopens a failure only once across concurrent passes`() = runBlocking {
        val listing = listing("feed-retry")
        store.claim(market, listing, "15")
        repeat(5) { store.recordFailure(market, "15") }
        assertTrue(store.setState(market, "15", setOf(FeedState.PENDING), FeedState.FAILED))
        val restarted = DatabaseReviewFeedStore(database)
        val failed = restarted.entriesOf(market, listing).single()
        assertFalse(restarted.retryFailed(failed.copy(updatedAt = failed.updatedAt.minusDays(1))))
        val winners = (1..12).map { async(Dispatchers.IO) { restarted.retryFailed(failed) } }.awaitAll()
        assertEquals(1, winners.count { it })
        val reopened = store.entriesOf(market, listing).single()
        assertEquals(FeedState.PENDING, reopened.state)
        assertEquals(0, reopened.attempts)
    }

    @Test
    fun `a post is stored only for a pending row, and a second store of it is refused`() = runBlocking {
        val listing = listing("feed-posted")
        store.seed(market, listing, listOf("1"))
        store.claim(market, listing, "2")

        assertFalse(store.markPosted(market, "1", 5L, 900L, hash))
        assertTrue(store.markPosted(market, "2", 5L, 901L, hash))
        assertFalse(store.markPosted(market, "2", 5L, 902L, hash))

        val posted = store.entriesOf(market, listing).single { it.reviewRef == "2" }
        assertEquals(FeedState.POSTED, posted.state)
        assertEquals(901L, posted.messageId)
        assertEquals(FeedState.SEEDED, stateOf(listing, "1"))
    }

    @Test
    fun `seeding marks the listing and keeps rows that exist, a removed review listed again is claimed again`() = runBlocking {
        val listing = listing("feed-seed")
        assertFalse(store.isSeeded(market, listing))

        store.seed(market, listing, listOf("1", "2", "2"))
        store.claim(market, listing, "3")
        store.seed(market, listing, listOf("3"))

        assertTrue(store.isSeeded(market, listing))
        assertEquals(FeedState.PENDING, stateOf(listing, "3"))
        assertFalse(store.claim(market, listing, "1"))
        assertTrue(store.setState(market, "1", setOf(FeedState.SEEDED), FeedState.REMOVED))
        assertTrue(store.claim(market, listing, "1"))
        assertEquals(FeedState.PENDING, stateOf(listing, "1"))
    }

    @Test
    fun `misses and failures count up and a state moves only from the expected one`() = runBlocking {
        val listing = listing("feed-count")
        store.claim(market, listing, "7")
        store.markPosted(market, "7", 5L, 950L, hash)

        assertEquals(1, store.recordMiss(market, "7"))
        assertEquals(2, store.recordMiss(market, "7"))
        store.clearMisses(market, "7")
        assertEquals(0, store.entriesOf(market, listing).single().misses)
        assertFalse(store.setState(market, "7", setOf(FeedState.PENDING), FeedState.FAILED))
        assertEquals(1, store.recordFailure(market, "7"))
    }
}
