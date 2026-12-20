package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.reviews.ImportedReview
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
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val base = Instant.parse("2026-06-01T10:00:00Z")

    private suspend fun stored(text: String, hash: String = text.padEnd(64, 'x')): Long =
        checkNotNull(audited.write(staff, reason) { scope -> store.insertImported(scope, ImportedReview(hash, "Jane", 4, text, base)).also { scope.noChange() } })

    private suspend fun entries(id: Long) = log.history(AuditTarget(AuditTargetKind.REVIEW, id))

    private suspend fun public() = store.publicPage(50, null).reviews.map { it.text }

    @Test
    fun `hiding takes a review off the public list with who and why, and hiding again records nothing`() = runBlocking {
        val id = stored("one")

        val first = moderation.hide(staff, reason, id)
        val second = moderation.hide(staff, reason, id)

        assertEquals(ReviewState.HIDDEN, assertIs<ReviewModerationResult.Changed>(first).review.state)
        assertIs<ReviewModerationResult.Unchanged>(second)
        assertEquals(emptyList<String?>(), public())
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
        val id = stored("one")
        moderation.hide(staff, reason, id)

        val restored = moderation.restore(staff, reason, id)
        val again = moderation.restore(staff, reason, id)

        assertEquals(ReviewState.VISIBLE, assertIs<ReviewModerationResult.Changed>(restored).review.state)
        assertIs<ReviewModerationResult.Unchanged>(again)
        assertEquals(listOf("one"), public())
        assertEquals(listOf("review.hide", "review.restore"), entries(id).map { it.action.value })
    }

    @Test
    fun `a visible review is deleted and keeps no content`() = runBlocking {
        val id = stored("Text of one")

        val deleted = moderation.delete(staff, reason, id)

        assertEquals(ReviewState.DELETED, assertIs<ReviewModerationResult.Changed>(deleted).review.state)
        val stored = checkNotNull(store.find(id))
        assertNull(stored.text)
        assertNull(stored.author)
        assertNull(stored.rating)
        val entry = entries(id).last()
        assertEquals("review.delete", entry.action.value)
        val before = checkNotNull(entry.before).values
        assertEquals("Text of one", before["text"])
        assertEquals("4", before["rating"])
        assertEquals("Jane", before["author"])
        assertEquals("DELETED", entry.after?.values?.get("state"))
        assertTrue(before.keys.none { it.contains("buyer", ignoreCase = true) })
    }

    @Test
    fun `deleting again answers already deleted without a new entry`() = runBlocking {
        val id = stored("one")
        moderation.hide(staff, reason, id)
        moderation.delete(staff, reason, id)
        val before = entries(id).size

        assertEquals(ReviewModerationResult.AlreadyDeleted, moderation.delete(staff, reason, id))
        assertEquals(ReviewModerationResult.AlreadyDeleted, moderation.restore(staff, reason, id))
        assertEquals(before, entries(id).size)
    }

    @Test
    fun `an unknown review is not found and records nothing`() = runBlocking {
        assertEquals(ReviewModerationResult.NotFound, moderation.hide(staff, reason, 9_999_999L))
        assertEquals(ReviewModerationResult.NotFound, moderation.restore(staff, reason, 9_999_999L))
        assertEquals(ReviewModerationResult.NotFound, moderation.delete(staff, reason, 9_999_999L))
        assertEquals(0, entries(9_999_999L).size)
    }
}
