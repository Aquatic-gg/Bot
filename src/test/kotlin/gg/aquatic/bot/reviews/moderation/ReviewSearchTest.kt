package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.store.ReviewStore
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewSearchTest {
    private val store = mockk<ReviewStore>()
    private val trail = RecordingAuditTrail()
    private val search = ReviewSearch(store, trail, MutableClock())

    @Test
    fun `a search records one access naming the filter kinds and never their values`() = runTest {
        coEvery { store.adminPage(any(), any(), any()) } returns ReviewPage(emptyList(), null)

        search.search(Actor.Staff(5), setOf(9), ReviewFilter(productId = 77, rating = 1, state = ReviewState.HIDDEN), 10, null, "/api/v1/admin/reviews/search")

        val entry = trail.events.single()
        assertEquals(StaffAuditAction.REVIEW_LIST, entry.action)
        assertEquals(StaffAuditOutcome.SUCCEEDED, entry.outcome)
        assertEquals(5L, entry.actorId)
        assertEquals("product,rating,state", entry.detail)
    }

    @Test
    fun `an unfiltered search is recorded with no kinds`() = runTest {
        coEvery { store.adminPage(any(), any(), any()) } returns ReviewPage(emptyList(), null)

        search.search(Actor.Staff(5), emptySet(), ReviewFilter(), 10, null, "/api/v1/admin/reviews/search")

        assertEquals("", trail.events.single().detail)
    }
}
