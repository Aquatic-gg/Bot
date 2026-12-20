package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewState
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Tag("integration")
class DatabaseReviewStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseReviewStore(database)
    private val audited = AuditedTransactions(database)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val base = Instant.parse("2026-06-01T10:00:00Z")

    private fun hash(seed: Char) = seed.toString().repeat(64)

    private fun upload(seed: Char, rating: Int? = 5, day: Long? = 0, text: String = "Great $seed"): Long = runBlocking {
        audited.write(Actor.Staff(111L), reason) { scope ->
            val id = store.insertImported(
                scope,
                ImportedReview(hash(seed), "Author $seed", rating, text, day?.let { base.plusSeconds(it * 86_400) }),
            )
            scope.noChange()
            checkNotNull(id)
        }
    }

    private fun publicTexts() = runBlocking { store.publicPage(50, null).reviews.map { it.text } }

    private fun moderate(id: Long, state: ReviewState) = runBlocking {
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.setState(scope, id, state, scope.subject(111L), "because tests", base)
            scope.noChange()
        }
    }

    @Test
    fun `an upload is stored in full and listed publicly`() = runBlocking {
        val id = upload('a', rating = 4)

        val review = assertNotNull(store.find(id))
        assertEquals("Great a", review.text)
        assertEquals("Author a", review.author)
        assertEquals(4, review.rating)
        assertEquals(base, review.reviewedAt)
        assertEquals(ReviewState.VISIBLE, review.state)
        assertEquals(listOf("Great a"), publicTexts())
    }

    @Test
    fun `a hidden review leaves the public list and restoring it shows it again with who restored it`() = runBlocking {
        val id = upload('a')

        moderate(id, ReviewState.HIDDEN)
        assertEquals(emptyList<String?>(), publicTexts())
        assertEquals(ReviewState.HIDDEN, store.find(id)?.state)

        moderate(id, ReviewState.VISIBLE)
        assertEquals(listOf("Great a"), publicTexts())
        val mark = assertNotNull(store.find(id)?.moderation)
        assertEquals(111L, mark.userId)
        assertEquals("because tests", mark.reason)
    }

    @Test
    fun `a deleted review keeps no content and is not public`() = runBlocking {
        val id = upload('a')
        audited.write(Actor.Staff(111L), reason) { scope ->
            store.erase(scope, id, scope.subject(111L), "because tests", base)
            scope.noChange()
        }

        val deleted = assertNotNull(store.find(id))
        assertEquals(ReviewState.DELETED, deleted.state)
        assertNull(deleted.text)
        assertNull(deleted.author)
        assertNull(deleted.rating)
        assertEquals(emptyList<String?>(), publicTexts())
    }

    @Test
    fun `pages of two over five reviews list each once, newest first, undated last`() = runBlocking {
        upload('a', day = 1)
        upload('b', day = 4)
        upload('c', day = 2)
        upload('d', day = 3)
        upload('e', day = null)

        val seen = mutableListOf<String?>()
        var cursor: ReviewCursor? = null
        var pages = 0
        do {
            val page = store.publicPage(2, cursor)
            seen += page.reviews.map { it.text }
            cursor = page.next?.let { ReviewCursor.parse(it.encode()) }
            pages++
        } while (cursor != null)

        assertEquals(3, pages)
        assertEquals(listOf<String?>("Great b", "Great d", "Great c", "Great a", "Great e"), seen)
    }

    @Test
    fun `the aggregate counts only the listed rows and leaves unrated ones out of the average`() = runBlocking {
        upload('a', rating = 5)
        upload('b', rating = 4)
        upload('c', rating = 4)
        moderate(upload('d', rating = 1), ReviewState.HIDDEN)
        upload('e', rating = null)

        val aggregate = store.aggregate()

        assertEquals(4, aggregate.count)
        assertEquals(3, aggregate.rated)
        assertEquals(BigDecimal("4.33"), aggregate.average)
        assertEquals(mapOf(1 to 0, 2 to 0, 3 to 0, 4 to 2, 5 to 1), aggregate.stars)
        assertEquals(aggregate.count, store.publicPage(50, null).reviews.size)
    }

    @Test
    fun `the staff list filters by rating and state and shows hidden reviews`() = runBlocking {
        upload('a', rating = 5)
        val hidden = upload('b', rating = 4)
        upload('c', rating = 4)
        moderate(hidden, ReviewState.HIDDEN)

        assertEquals(3, store.adminPage(ReviewFilter(), 50, null).reviews.size)
        assertEquals(listOf(hidden), store.adminPage(ReviewFilter(state = ReviewState.HIDDEN), 50, null).reviews.map { it.id })
        assertEquals(2, store.adminPage(ReviewFilter(rating = 4), 50, null).reviews.size)
        assertEquals(listOf(hidden), store.adminPage(ReviewFilter(rating = 4, state = ReviewState.HIDDEN), 50, null).reviews.map { it.id })
    }

    @Test
    fun `an upload with a known hash is refused, a deleted one included`() = runBlocking {
        val review = ImportedReview(hash('c'), "Legacy", 5, "Nice", base)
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
    fun `a review is found by its hash`() = runBlocking {
        val id = upload('f')

        val found = audited.write(Actor.Staff(111L), reason) { scope ->
            val review = store.findByHash(scope, hash('f'))
            scope.noChange()
            review
        }

        assertEquals(id, found?.id)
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
