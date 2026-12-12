package gg.aquatic.bot.reconcile

import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class RoleChangeLimiterTest {
    @Test
    fun `five changes pass at once and the sixth waits for the window`() = runTest {
        val limiter = RoleChangeLimiter(nowMillis = { currentTime }, pause = { delay(it) })
        val times = List(6) { limiter.acquire(); currentTime }
        assertEquals(listOf(0L, 0, 0, 0, 0, 1_000), times)
    }

    @Test
    fun `eleven changes take two virtual seconds`() = runTest {
        val limiter = RoleChangeLimiter(nowMillis = { currentTime }, pause = { delay(it) })
        repeat(11) { limiter.acquire() }
        assertEquals(2_000, currentTime)
    }

    @Test
    fun `changes spread over the window do not wait`() = runTest {
        val limiter = RoleChangeLimiter(nowMillis = { currentTime }, pause = { delay(it) })
        repeat(10) {
            limiter.acquire()
            delay(250)
        }
        assertEquals(2_500, currentTime)
    }
}
