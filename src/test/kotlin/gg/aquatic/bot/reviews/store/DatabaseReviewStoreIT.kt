package gg.aquatic.bot.reviews.store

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
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.ReviewState
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class DatabaseReviewStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseReviewStore(database)
    private val audited = AuditedTransactions(database)
    private val market = Marketplace.BUILTBYBIT
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val base = Instant.parse("2026-06-01T10:00:00Z")

    private fun listing(slug: String, external: String = "42"): ListingRef = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates $slug", null, 7L, null, null)).value
        val result = ProductService(audited).create(Actor.Staff(111L), reason, input)
        ListingRef(assertIs<ProductResult.Ok<Product>>(result).value.id, external)
    }

    private fun record(ref: String, rating: Int = 5, day: Long = 0, verified: Boolean = false, text: String = "Great $ref") =
        ReviewRecord(ref, rating, text, base.plusSeconds(day * 86_400), verified, "https://example.com/r/$ref")

    private fun publicRefs(productId: Long? = null) = runBlocking { store.publicPage(productId, 50, null).reviews.map { it.reviewRef } }

    private fun moderate(id: Long, state: ReviewState) = runBlocking {
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.setState(scope, id, state, scope.subject(111L), "because tests", base)
            scope.noChange()
        }
    }

    private fun idOf(listing: ListingRef, ref: String) =
        runBlocking { store.adminPage(ReviewFilter(productId = listing.productId), 50, null).reviews.single { it.reviewRef == ref }.id }

    @Test
    fun `a complete answer is stored in full, and the same answer again changes nothing`() = runBlocking {
        val listing = listing("store-full")
        val first = store.record(market, listing, listOf(record("1", rating = 4, verified = true)))
        val again = store.record(market, listing, listOf(record("1", rating = 4, verified = true)))

        assertEquals(1, first.created)
        assertEquals(0, again.created + again.updated + again.delisted)
        val review = store.publicPage(listing.productId, 10, null).reviews.single()
        assertEquals("Great 1", review.text)
        assertEquals(4, review.rating)
        assertTrue(review.verifiedBuyer)
        assertEquals(base, review.reviewedAt)
        assertEquals(ReviewOrigin.MARKETPLACE, review.origin)
        assertEquals("https://example.com/r/1", review.sourceUrl)
        assertEquals(1, store.adminPage(ReviewFilter(productId = listing.productId), 10, null).reviews.size)
    }

    @Test
    fun `a changed text or badge is updated in place`() = runBlocking {
        val listing = listing("store-edit")
        store.record(market, listing, listOf(record("1")))
        val outcome = store.record(market, listing, listOf(record("1", text = "Edited", verified = true)))

        assertEquals(1, outcome.updated)
        val review = store.publicPage(listing.productId, 10, null).reviews.single()
        assertEquals("Edited", review.text)
        assertTrue(review.verifiedBuyer)
    }

    @Test
    fun `a hidden review stays hidden after the poll sees it again, and a deleted one is never refilled`() = runBlocking {
        val listing = listing("store-moderated")
        store.record(market, listing, listOf(record("1"), record("2")))
        moderate(idOf(listing, "1"), ReviewState.HIDDEN)
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.erase(scope, idOf(listing, "2"), scope.subject(111L), "because tests", base)
            scope.noChange()
        }

        val outcome = store.record(market, listing, listOf(record("1", text = "Changed"), record("2", text = "Back again")))

        assertEquals(setOf("1", "2"), store.suppressed(market, listing))
        assertEquals(emptyList<String?>(), publicRefs(listing.productId))
        assertEquals(0, outcome.created)
        val deleted = store.find(idOf(listing, "2"))
        assertNotNull(deleted)
        assertEquals(ReviewState.DELETED, deleted.state)
        assertNull(deleted.text)
        assertNull(deleted.author)
        assertNull(deleted.rating)
        assertEquals(ReviewState.HIDDEN, store.find(idOf(listing, "1"))?.state)
    }

    @Test
    fun `restoring a hidden review shows it again with who restored it`() = runBlocking {
        val listing = listing("store-restore")
        store.record(market, listing, listOf(record("1")))
        val id = idOf(listing, "1")
        moderate(id, ReviewState.HIDDEN)
        moderate(id, ReviewState.VISIBLE)

        assertEquals(listOf("1"), publicRefs(listing.productId))
        val mark = assertNotNull(store.find(id)?.moderation)
        assertEquals(111L, mark.userId)
        assertEquals("because tests", mark.reason)
    }

    @Test
    fun `a review missing from a complete answer is delisted and listed again when it returns`() = runBlocking {
        val listing = listing("store-delist")
        store.record(market, listing, listOf(record("1"), record("2"), record("3")))

        val gone = store.record(market, listing, listOf(record("1"), record("2")))
        assertEquals(1, gone.delisted)
        assertEquals(setOf("1", "2"), publicRefs(listing.productId).toSet())

        val back = store.record(market, listing, listOf(record("1"), record("2"), record("3")))
        assertEquals(1, back.updated)
        assertEquals(setOf("1", "2", "3"), publicRefs(listing.productId).toSet())
    }

    @Test
    fun `an answer that lists none of the stored reviews delists nothing`() = runBlocking {
        val listing = listing("store-canary")
        store.record(market, listing, listOf(record("1"), record("2")))

        val outcome = store.record(market, listing, emptyList())

        assertTrue(outcome.canary)
        assertEquals(0, outcome.delisted)
        assertEquals(setOf("1", "2"), publicRefs(listing.productId).toSet())
    }

    @Test
    fun `a single stored review that disappears is delisted`() = runBlocking {
        val listing = listing("store-single")
        store.record(market, listing, listOf(record("1")))

        val outcome = store.record(market, listing, emptyList())

        assertFalse(outcome.canary)
        assertEquals(1, outcome.delisted)
        assertEquals(emptyList<String?>(), publicRefs(listing.productId))
    }

    @Test
    fun `pages of two over five reviews list each once, newest first, undated last`() = runBlocking {
        val listing = listing("store-pages")
        store.record(market, listing, listOf(record("1", day = 1), record("2", day = 4), record("3", day = 2), record("4", day = 3)))
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.insertImported(scope, ImportedReview("a".repeat(63) + "1", "Legacy", listing.productId, null, "Old praise", null, null))
            scope.noChange()
        }

        val seen = mutableListOf<String?>()
        var cursor: ReviewCursor? = null
        var pages = 0
        do {
            val page = store.publicPage(listing.productId, 2, cursor)
            seen += page.reviews.map { it.reviewRef }
            cursor = page.next?.let { ReviewCursor.parse(it.encode()) }
            pages++
        } while (cursor != null)

        assertEquals(3, pages)
        assertEquals(listOf("2", "4", "3", "1", null), seen)
    }

    @Test
    fun `the aggregate counts only the listed rows and leaves unrated ones out of the average`() = runBlocking {
        val listing = listing("store-aggregate")
        store.record(market, listing, listOf(record("1", rating = 5), record("2", rating = 4), record("3", rating = 4), record("4", rating = 1)))
        moderate(idOf(listing, "4"), ReviewState.HIDDEN)
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.insertImported(scope, ImportedReview("b".repeat(64), "Legacy", listing.productId, null, "Unrated", null, null))
            scope.noChange()
        }

        val aggregate = store.aggregate(listing.productId)

        assertEquals(4, aggregate.count)
        assertEquals(3, aggregate.rated)
        assertEquals(BigDecimal("4.33"), aggregate.average)
        assertEquals(mapOf(1 to 0, 2 to 0, 3 to 0, 4 to 2, 5 to 1), aggregate.stars)
        assertEquals(aggregate.count, store.publicPage(listing.productId, 50, null).reviews.size)
        val byProduct = store.aggregatesByProduct().entries.single { it.key.id == listing.productId }
        assertEquals(aggregate, byProduct.value)
    }

    @Test
    fun `an author name is filled once, for the reviews that have content`() = runBlocking {
        val listing = listing("store-names")
        store.record(market, listing, listOf(record("1"), record("2")))

        assertEquals(listOf("1", "2"), store.namesMissing(market, listing, 10))
        assertTrue(store.setAuthor(market, "1", "Alex"))
        assertFalse(store.setAuthor(market, "1", "Other"))
        assertEquals(listOf("2"), store.namesMissing(market, listing, 10))
        assertEquals("Alex", store.publicPage(listing.productId, 10, null).reviews.single { it.reviewRef == "1" }.author)
    }

    @Test
    fun `an upload with a known hash is refused, a deleted one included`() = runBlocking {
        val listing = listing("store-import")
        val review = ImportedReview("c".repeat(64), "Legacy", listing.productId, 5, "Nice", base, null)
        val ids = audited.write(Actor.Staff(111L), reason) { scope ->
            val first = store.insertImported(scope, review)
            store.erase(scope, checkNotNull(first), scope.subject(111L), "because tests", base)
            val second = store.insertImported(scope, review)
            scope.noChange()
            first to second
        }

        assertNotNull(ids.first)
        assertNull(ids.second)
        assertEquals(ReviewState.DELETED, store.find(checkNotNull(ids.first))?.state)
    }

    @Test
    fun `the cursor rejects anything it did not encode`() {
        val cursor = ReviewCursor(base, 7)

        assertEquals(cursor, ReviewCursor.parse(cursor.encode()))
        assertNull(ReviewCursor.parse(""))
        assertNull(ReviewCursor.parse("not a cursor!"))
        assertNull(ReviewCursor.parse("eDoy"))
        assertNull(ReviewCursor.parse("MToyOjM"))
        assertNull(ReviewCursor.parse("a".repeat(200)))
    }
}
