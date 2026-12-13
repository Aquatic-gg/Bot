package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.http.RateLimiter
import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LoginStatesTest {
    private val clock = MutableClock()
    private val states = LoginStates(clock)

    private fun open(next: String, store: LoginStates = states): String = assertNotNull(store.create(next)).state

    @Test
    fun `a state returns its target once`() {
        val token = open("/panel/sessions")

        assertEquals("/panel/sessions", states.consume(token)?.next)
        assertNull(states.consume(token))
    }

    @Test
    fun `a consumed state hands back its verifier once and the challenge is the S256 of it`() {
        val started = assertNotNull(states.create("/panel"))

        val pending = assertNotNull(states.consume(started.state))

        assertEquals(43, pending.verifier.length)
        assertEquals(LoginStates.challengeOf(pending.verifier), started.challenge)
        assertNull(states.consume(started.state))
        assertNotEquals(pending.verifier, assertNotNull(states.consume(open("/panel"))).verifier)
    }

    @Test
    fun `an expired state has no verifier`() {
        val token = open("/panel")

        clock.advance(Duration.ofMinutes(10).plusSeconds(1))

        assertNull(states.consume(token))
    }

    @Test
    fun `the challenge follows the RFC 7636 example`() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            LoginStates.challengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun `an unknown state is refused`() {
        assertNull(states.consume("never-issued"))
    }

    @Test
    fun `a state used after 10 minutes and a second is refused`() {
        val token = open("/panel")

        clock.advance(Duration.ofMinutes(10).plusSeconds(1))

        assertNull(states.consume(token))
    }

    @Test
    fun `a state used just before the ttl is accepted`() {
        val token = open("/panel")

        clock.advance(Duration.ofMinutes(9).plusSeconds(59))

        assertEquals("/panel", states.consume(token)?.next)
    }

    @Test
    fun `a sweep drops only the expired states and counts them`() {
        val old = open("/panel/old")
        clock.advance(Duration.ofMinutes(6))
        val young = open("/panel/young")
        clock.advance(Duration.ofMinutes(5))

        assertEquals(1, states.sweep())

        assertEquals(1, states.size())
        assertNull(states.consume(old))
        assertEquals("/panel/young", states.consume(young)?.next)
    }

    @Test
    fun `every login the global limit allows within the ttl is kept`() {
        val perTtl = RateLimiter.GLOBAL_LIMIT * LoginStates.TTL.toMinutes().toInt()

        repeat(perTtl) { assertNotNull(states.create("/panel")) }

        assertEquals(perTtl, states.size())
    }

    @Test
    fun `a full store refuses new states until some expire or are used`() {
        val small = LoginStates(clock, capacity = 2)
        val first = open("/panel", small)
        assertNotNull(small.create("/panel"))

        assertNull(small.create("/panel"))

        small.consume(first)
        assertNotNull(small.create("/panel"))
        assertNull(small.create("/panel"))

        clock.advance(Duration.ofMinutes(11))
        assertNotNull(small.create("/panel"))
    }
}
