package gg.aquatic.bot.api.service

import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class ReplayGuardTest {
    private val clock = MutableClock()

    @Test
    fun `a signature seen within the window is a replay, and usable again after`() {
        val guard = ReplayGuard(clock)

        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("a"))
        clock.advance(Duration.ofSeconds(121))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("a"))
        clock.advance(Duration.ofSeconds(1))
        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("a"))
    }

    @Test
    fun `a call is a replay for as long as its timestamp still verifies, to the last millisecond`() {
        val timestamp = 1_700_000_000L
        val secret = "0123456789abcdef0123456789abcdef".toByteArray()
        val verifier = RequestSignature(ServiceKeys(mapOf("site" to secret)), clock)
        val signed = RequestSignature.sign(secret, timestamp.toString(), "POST", "/p", "1", ByteArray(0))
        fun verdict() = verifier.verify("site", timestamp.toString(), "1", signed, "POST", "/p", ByteArray(0))
        val guard = ReplayGuard(clock)

        // The earliest instant the timestamp is accepted: the first use, remembered from here.
        clock.advance(Duration.ofSeconds(timestamp - RequestSignature.MAX_SKEW_SECONDS - clock.instant().epochSecond))
        assertEquals(RequestSignature.Verdict.Valid(signed), verdict())
        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit(signed))

        // The last instant it is still accepted (the second after +60 s starts at +61 s).
        clock.advance(Duration.ofMillis(2 * RequestSignature.MAX_SKEW_SECONDS * 1000 + 999))
        assertEquals(RequestSignature.Verdict.Valid(signed), verdict())
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit(signed))

        clock.advance(Duration.ofMillis(1))
        assertEquals(RequestSignature.Verdict.Rejected("stale_timestamp"), verdict())
    }

    @Test
    fun `a full guard admits nothing new and does not forget a live signature`() {
        val guard = ReplayGuard(clock, capacity = 3)
        listOf("a", "b", "c").forEach { assertEquals(ReplayGuard.Outcome.FRESH, guard.admit(it)) }

        assertEquals(ReplayGuard.Outcome.FULL, guard.admit("d"))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("a"))
    }

    @Test
    fun `expired entries make room again`() {
        val guard = ReplayGuard(clock, capacity = 2)
        guard.admit("a")
        clock.advance(Duration.ofSeconds(60))
        guard.admit("b")
        assertEquals(ReplayGuard.Outcome.FULL, guard.admit("c"))

        clock.advance(Duration.ofSeconds(62))

        assertEquals(ReplayGuard.Outcome.FRESH, guard.admit("c"))
        assertEquals(ReplayGuard.Outcome.REPLAY, guard.admit("b"))
    }
}
