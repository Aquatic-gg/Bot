package gg.aquatic.bot.panel.session

import gg.aquatic.bot.panel.auth.LoginStates
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SessionSweepJobTest {
    private val clock = MutableClock()
    private val store = SessionStore(clock)
    private val states = LoginStates(clock)
    private val job = SessionSweepJob(store, states)

    @Test
    fun `a run removes expired sessions and expired login states`() = runTest {
        store.create(1L, setOf(10L), setOf(Permission.DASHBOARD_VIEW))
        assertNotNull(states.create("/panel"))

        clock.advance(Duration.ofHours(1))
        job.run()

        assertTrue(store.list().isEmpty())
        assertEquals(0, states.size())
    }

    @Test
    fun `a run keeps live sessions and login states`() = runTest {
        store.create(1L, setOf(10L), setOf(Permission.DASHBOARD_VIEW))
        assertNotNull(states.create("/panel"))

        clock.advance(Duration.ofMinutes(1))
        job.run()

        assertEquals(1, store.list().size)
        assertEquals(1, states.size())
    }
}
