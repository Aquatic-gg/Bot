package gg.aquatic.bot.privacy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MemberOperationsTest {
    private val operations = MemberOperations()

    @Test
    fun `a blocked flag cannot pin its other participant`() {
        assertNotNull(operations.beginErasure(7)).use {
            assertNull(operations.enter(8, 7))
            assertNull(operations.enter(7))
            assertNotNull(operations.beginErasure(8)).close()
        }
        assertNotNull(operations.enter(7, 8)).close()
    }

    @Test
    fun `a failed nested operation releases only its own participants`() {
        assertNotNull(operations.enter(7)).use {
            assertFailsWith<IllegalStateException> {
                assertNotNull(operations.enter(7, 8)).use { error("channel unavailable") }
            }
            assertNull(operations.beginErasure(7))
            assertNotNull(operations.beginErasure(8)).close()
        }
        assertNotNull(operations.beginErasure(7)).close()
    }

    @Test
    fun `concurrent attempts cannot erase a participant during an active operation`() = runBlocking {
        val active = AtomicInteger()
        val erasing = AtomicInteger()
        List(8) { worker ->
            async(Dispatchers.Default) {
                repeat(500) {
                    if (worker % 2 == 0) {
                        operations.enter(1, 2)?.use {
                            active.incrementAndGet()
                            assertEquals(0, erasing.get())
                            active.decrementAndGet()
                        }
                    } else {
                        operations.beginErasure(2)?.use {
                            assertEquals(1, erasing.incrementAndGet())
                            assertEquals(0, active.get())
                            erasing.decrementAndGet()
                        }
                    }
                }
            }
        }.awaitAll()
        assertNotNull(operations.beginErasure(2)).close()
    }
}
