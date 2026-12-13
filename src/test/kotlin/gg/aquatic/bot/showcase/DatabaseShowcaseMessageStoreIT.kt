package gg.aquatic.bot.showcase

import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@Tag("integration")
class DatabaseShowcaseMessageStoreIT {
    private val store = DatabaseShowcaseMessageStore(PostgresTestDatabase.startedService())
    private val at = Instant.parse("2026-03-01T12:00:00Z")
    private val hash = "a".repeat(64)

    @Test
    fun `a saved message is read back and saving the slot again replaces it`() = runBlocking {
        val first = ShowcaseMessage("product:1", 10L, 100L, hash, at)
        store.save(first)
        assertEquals(first, store.find("product:1"))

        val second = first.copy(messageId = 101L, contentHash = "b".repeat(64), updatedAt = at.plusSeconds(60))
        store.save(second)

        assertEquals(second, store.find("product:1"))
        assertEquals(listOf(second), store.all())
    }

    @Test
    fun `a removed slot is gone and the others stay`() = runBlocking {
        store.save(ShowcaseMessage("product:1", 10L, 100L, hash, at))
        store.save(ShowcaseMessage("product:2", 10L, 200L, hash, at))

        store.remove("product:1")

        assertNull(store.find("product:1"))
        assertEquals(listOf("product:2"), store.all().map { it.slot })
    }
}
