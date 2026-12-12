package gg.aquatic.bot.panel.auth

import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LoginStatesTest {
    private val clock = MutableClock()
    private val states = LoginStates(clock)

    @Test
    fun `a state returns its target once`() {
        val token = assertNotNull(states.create("/panel/sessions"))

        assertEquals("/panel/sessions", states.consume(token))
        assertNull(states.consume(token))
    }

    @Test
    fun `an unknown state is refused`() {
        assertNull(states.consume("never-issued"))
    }

    @Test
    fun `a state used after 10 minutes and a second is refused`() {
        val token = assertNotNull(states.create("/panel"))

        clock.advance(Duration.ofMinutes(10).plusSeconds(1))

        assertNull(states.consume(token))
    }

    @Test
    fun `a state used just before the ttl is accepted`() {
        val token = assertNotNull(states.create("/panel"))

        clock.advance(Duration.ofMinutes(9).plusSeconds(59))

        assertEquals("/panel", states.consume(token))
    }

    @Test
    fun `a sweep drops only the expired states and counts them`() {
        val old = assertNotNull(states.create("/panel/old"))
        clock.advance(Duration.ofMinutes(6))
        val young = assertNotNull(states.create("/panel/young"))
        clock.advance(Duration.ofMinutes(5))

        assertEquals(1, states.sweep())

        assertEquals(1, states.size())
        assertNull(states.consume(old))
        assertEquals("/panel/young", states.consume(young))
    }

    @Test
    fun `every login the global limit allows within the ttl is kept and only the 5001st is refused`() {
        val perTtl = LoginRateLimiter.GLOBAL_LIMIT * LoginStates.TTL.toMinutes().toInt()
        assertEquals(3000, perTtl)

        repeat(perTtl) { assertNotNull(states.create("/panel")) }
        assertEquals(perTtl, states.size())

        repeat(5000 - perTtl) { assertNotNull(states.create("/panel")) }
        assertNull(states.create("/panel"))
    }

    @Test
    fun `a full store refuses new states until some expire or are used`() {
        val small = LoginStates(clock, capacity = 2)
        val first = assertNotNull(small.create("/panel"))
        assertNotNull(small.create("/panel"))

        assertNull(small.create("/panel"))

        small.consume(first)
        assertNotNull(small.create("/panel"))
        assertNull(small.create("/panel"))

        clock.advance(Duration.ofMinutes(11))
        assertNotNull(small.create("/panel"))
    }
}
