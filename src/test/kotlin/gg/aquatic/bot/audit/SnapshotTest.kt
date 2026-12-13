package gg.aquatic.bot.audit

import kotlin.test.Test
import kotlin.test.assertEquals

class SnapshotTest {
    @Test
    fun `json has sorted keys and keeps nulls`() {
        val snapshot = Snapshot(linkedMapOf("name" to "Crates", "slug" to "crates", "category" to null))

        assertEquals("""{"category":null,"name":"Crates","slug":"crates"}""", snapshot.toJson())
    }

    @Test
    fun `json escapes quotes and round trips`() {
        val snapshot = Snapshot(mapOf("name" to "a \"quoted\" \\ name\nnext", "empty" to "", "role" to null))

        assertEquals(snapshot, Snapshot.fromJson(snapshot.toJson()))
    }
}
