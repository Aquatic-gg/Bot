package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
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
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.store.DatabaseReviewStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class ReviewModerationIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseReviewStore(database)
    private val audited = AuditedTransactions(database)
    private val moderation = ReviewModeration(audited, store)
    private val log = AuditLog(database)
    private val staff = Actor.Staff(111L)
    private val market = Marketplace.BUILTBYBIT
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val base = Instant.parse("2026-06-01T10:00:00Z")

    private fun listing(slug: String): ListingRef = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates $slug", null, 7L, null, null)).value
        val result = ProductService(audited).create(staff, reason, input)
        ListingRef(assertIs<ProductResult.Ok<Product>>(result).value.id, "42")
    }

    private suspend fun stored(listing: ListingRef, ref: String): Long {
        store.record(market, listing, listOf(ReviewRecord(ref, 4, "Text of $ref", base, false, "https://example.com/r/$ref")))
        return store.adminPage(ReviewFilter(productId = listing.productId), 50, null).reviews.single { it.reviewRef == ref }.id
    }

    private suspend fun entries(id: Long) = log.history(AuditTarget(AuditTargetKind.REVIEW, id))

    private suspend fun public(listing: ListingRef) = store.publicPage(listing.productId, 50, null).reviews.map { it.reviewRef }

    @Test
    fun `hiding takes a review off the public list with who and why, and hiding again records nothing`() = runBlocking {
        val listing = listing("mod-hide")
        val id = stored(listing, "1")

        val first = moderation.hide(staff, reason, id)
        val second = moderation.hide(staff, reason, id)

        assertEquals(ReviewState.HIDDEN, assertIs<ReviewModerationResult.Changed>(first).review.state)
        assertIs<ReviewModerationResult.Unchanged>(second)
        assertEquals(emptyList<String?>(), public(listing))
        val entry = entries(id).single()
        assertEquals("review.hide", entry.action.value)
        assertEquals(staff, entry.actor)
        assertEquals("because tests", entry.reason)
        assertEquals("VISIBLE", entry.before?.values?.get("state"))
        assertEquals("HIDDEN", entry.after?.values?.get("state"))
        assertEquals("because tests", store.find(id)?.moderation?.reason)
    }

    @Test
    fun `restoring shows the review again and restoring a visible one records nothing`() = runBlocking {
        val listing = listing("mod-restore")
        val id = stored(listing, "1")
        moderation.hide(staff, reason, id)

        val restored = moderation.restore(staff, reason, id)
        val again = moderation.restore(staff, reason, id)

        assertEquals(ReviewState.VISIBLE, assertIs<ReviewModerationResult.Changed>(restored).review.state)
        assertIs<ReviewModerationResult.Unchanged>(again)
        assertEquals(listOf("1"), public(listing))
        assertEquals(listOf("review.hide", "review.restore"), entries(id).map { it.action.value })
    }

    @Test
    fun `a visible marketplace review cannot be deleted, a hidden one can and its entry keeps the copy`() = runBlocking {
        val listing = listing("mod-delete")
        val id = stored(listing, "1")

        val refused = moderation.delete(staff, reason, id)
        moderation.hide(staff, reason, id)
        val deleted = moderation.delete(staff, reason, id)

        assertEquals(ReviewModerationResult.StillVisible, refused)
        assertEquals(ReviewState.DELETED, assertIs<ReviewModerationResult.Changed>(deleted).review.state)
        val stored = checkNotNull(store.find(id))
        assertNull(stored.text)
        assertNull(stored.author)
        assertNull(stored.rating)
        assertNull(stored.sourceUrl)
        val entry = entries(id).last()
        assertEquals("review.delete", entry.action.value)
        val before = checkNotNull(entry.before).values
        assertEquals("Text of 1", before["text"])
        assertEquals("https://example.com/r/1", before["sourceUrl"])
        assertEquals("4", before["rating"])
        assertEquals("mod-delete", before["product"])
        assertEquals("1", before["reviewRef"])
        assertEquals("DELETED", entry.after?.values?.get("state"))
        assertTrue(before.keys.none { it.contains("buyer", ignoreCase = true) })
    }

    @Test
    fun `deleting again answers already deleted without a new entry`() = runBlocking {
        val listing = listing("mod-twice")
        val id = stored(listing, "1")
        moderation.hide(staff, reason, id)
        moderation.delete(staff, reason, id)
        val before = entries(id).size

        assertEquals(ReviewModerationResult.AlreadyDeleted, moderation.delete(staff, reason, id))
        assertEquals(ReviewModerationResult.AlreadyDeleted, moderation.restore(staff, reason, id))
        assertEquals(before, entries(id).size)
    }

    @Test
    fun `an imported review can be deleted while visible`() = runBlocking {
        val listing = listing("mod-import")
        val review = ImportedReview("d".repeat(64), "Legacy", listing.productId, null, "Nice plugin", null, null)
        val id = checkNotNull(audited.write(staff, reason) { scope -> store.insertImported(scope, review).also { scope.noChange() } })

        val deleted = moderation.delete(staff, reason, id)

        assertEquals(ReviewState.DELETED, assertIs<ReviewModerationResult.Changed>(deleted).review.state)
        assertEquals("Nice plugin", entries(id).single().before?.values?.get("text"))
    }

    @Test
    fun `an unknown review is not found and records nothing`() = runBlocking {
        assertEquals(ReviewModerationResult.NotFound, moderation.hide(staff, reason, 9_999_999L))
        assertEquals(ReviewModerationResult.NotFound, moderation.restore(staff, reason, 9_999_999L))
        assertEquals(ReviewModerationResult.NotFound, moderation.delete(staff, reason, 9_999_999L))
        assertEquals(0, entries(9_999_999L).size)
    }

    @Test
    fun `a deleted review stays deleted when the poll lists it again`() = runBlocking {
        val listing = listing("mod-poll")
        val id = stored(listing, "1")
        moderation.hide(staff, reason, id)
        moderation.delete(staff, reason, id)

        val outcome = store.record(market, listing, listOf(ReviewRecord("1", 5, "Back", base, true, null)))

        assertEquals(0, outcome.created)
        assertEquals(ReviewState.DELETED, store.find(id)?.state)
        assertNull(store.find(id)?.text)
        assertEquals(emptyList<String?>(), public(listing))
    }
}
