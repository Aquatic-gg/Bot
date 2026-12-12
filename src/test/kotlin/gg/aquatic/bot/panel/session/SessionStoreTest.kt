package gg.aquatic.bot.panel.session

import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionStoreTest {
    private val clock = MutableClock()
    private val store = SessionStore(clock)
    private val permissions = setOf(Permission.DASHBOARD_VIEW)

    private fun login(userId: Long = 1L) = store.create(userId, setOf(10L), permissions)

    @Test
    fun `a session idle for 30 minutes and a second is gone`() {
        val cookie = login().cookie

        clock.advance(Duration.ofMinutes(30).plusSeconds(1))

        assertNull(store.resolve(cookie))
    }

    @Test
    fun `a session used every 29 minutes stays alive`() {
        val cookie = login().cookie

        clock.advance(Duration.ofMinutes(29))
        assertNotNull(store.resolve(cookie))
        clock.advance(Duration.ofMinutes(29))

        assertNotNull(store.resolve(cookie))
    }

    @Test
    fun `a session touched every 10 minutes still ends after 8 hours`() {
        val cookie = login().cookie

        repeat(47) {
            clock.advance(Duration.ofMinutes(10))
            assertNotNull(store.resolve(cookie))
        }
        clock.advance(Duration.ofMinutes(10))

        assertNull(store.resolve(cookie))
    }

    @Test
    fun `the sixth login of a user ends the oldest session and keeps five`() {
        val cookies = (1..6).map {
            clock.advance(Duration.ofSeconds(1))
            login().cookie
        }

        assertNull(store.resolve(cookies.first()))
        cookies.drop(1).forEach { assertNotNull(store.resolve(it)) }
    }

    @Test
    fun `sessions of other users do not count against the limit`() {
        val other = login(userId = 2L).cookie

        repeat(6) { login(userId = 1L) }

        assertNotNull(store.resolve(other))
    }

    @Test
    fun `the global cap ends the oldest session`() {
        val small = SessionStore(clock, maxTotal = 3)
        val cookies = (1L..4L).map {
            clock.advance(Duration.ofSeconds(1))
            small.create(it, setOf(10L), permissions).cookie
        }

        assertNull(small.resolve(cookies.first()))
        assertEquals(3, small.list().size)
    }

    @Test
    fun `update after invalidate does not bring the session back`() {
        val cookie = login().cookie
        store.invalidate(cookie)

        val updated = store.update(cookie) { it.copy(roleIds = setOf(99L)) }

        assertNull(updated)
        assertNull(store.resolve(cookie))
    }

    @Test
    fun `update replaces the roles of a live session`() {
        val cookie = login().cookie

        store.update(cookie) { it.copy(roleIds = setOf(99L)) }

        assertEquals(setOf(99L), store.resolve(cookie)?.roleIds)
    }

    @Test
    fun `revoke by handle ends only that session`() {
        val first = login()
        val second = login()

        assertTrue(store.revoke(first.session.handle))

        assertNull(store.resolve(first.cookie))
        assertNotNull(store.resolve(second.cookie))
        assertEquals(false, store.revoke(first.session.handle))
    }

    @Test
    fun `the handle is not the cookie`() {
        val created = login()

        assertNotEquals(created.cookie, created.session.handle)
    }

    @Test
    fun `sweep removes expired sessions and counts them`() {
        login()
        login()
        clock.advance(Duration.ofMinutes(31))

        assertEquals(2, store.sweep())
        assertEquals(0, store.sweep())
    }

    @Test
    fun `eight threads logging in as one user leave exactly five sessions`() {
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val tasks = (1..8).map {
            pool.submit {
                start.await()
                repeat(50) { login() }
            }
        }
        start.countDown()
        tasks.forEach { it.get() }
        pool.shutdown()

        assertEquals(5, store.list().size)
    }
}
