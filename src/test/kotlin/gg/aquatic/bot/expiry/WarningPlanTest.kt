package gg.aquatic.bot.expiry

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class WarningPlanTest {
    private val expiry = Instant.parse("2026-03-10T12:00:00Z")

    private fun left(remaining: Duration, claimed: Set<NoticeKind> = emptySet()) = WarningPlan.of(expiry, expiry.minus(remaining), claimed)

    @Test
    fun `nothing is due before the longest lead`() {
        assertEquals(WarningPlan.None, left(Duration.ofDays(8)))
        assertEquals(WarningPlan.None, left(Duration.ofDays(7).plusSeconds(1)))
    }

    @Test
    fun `the long warning is due at exactly its lead`() {
        assertEquals(WarningPlan(NoticeKind.WARN_7D, emptyList()), left(Duration.ofDays(7)))
        assertEquals(WarningPlan(NoticeKind.WARN_7D, emptyList()), left(Duration.ofDays(3)))
    }

    @Test
    fun `the short warning follows a delivered long one`() {
        assertEquals(WarningPlan(NoticeKind.WARN_1D, emptyList()), left(Duration.ofDays(1), setOf(NoticeKind.WARN_7D)))
    }

    @Test
    fun `a bot that was down past both leads sends only the urgent warning`() {
        assertEquals(WarningPlan(NoticeKind.WARN_1D, listOf(NoticeKind.WARN_7D)), left(Duration.ofHours(23)))
    }

    @Test
    fun `a claimed warning is never planned again`() {
        assertEquals(WarningPlan.None, left(Duration.ofDays(3), setOf(NoticeKind.WARN_7D)))
        assertEquals(WarningPlan.None, left(Duration.ofHours(5), setOf(NoticeKind.WARN_7D, NoticeKind.WARN_1D)))
    }

    @Test
    fun `a longer warning is superseded, not sent, once the shorter one is claimed`() {
        assertEquals(WarningPlan(null, listOf(NoticeKind.WARN_7D)), left(Duration.ofHours(5), setOf(NoticeKind.WARN_1D)))
    }

    @Test
    fun `nothing is planned at or after the expiry`() {
        assertEquals(WarningPlan.None, WarningPlan.of(expiry, expiry, emptySet()))
        assertEquals(WarningPlan.None, WarningPlan.of(expiry, expiry.plusSeconds(1), emptySet()))
    }
}
