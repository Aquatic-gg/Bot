package gg.aquatic.bot.reconcile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoleDiffTest {
    private val managed = setOf(100L, 110L, 900L)

    private data class Row(val name: String, val current: Set<Long>, val desired: Set<Long>, val add: Set<Long>, val remove: Set<Long>)

    @Test
    fun `diff adds missing managed roles and removes stale ones`() {
        val rows = listOf(
            Row("no-op", setOf(100L, 900L), setOf(100L, 900L), emptySet(), emptySet()),
            Row("add only", emptySet(), setOf(100L, 900L), setOf(100L, 900L), emptySet()),
            Row("remove only", setOf(100L, 900L), emptySet(), emptySet(), setOf(100L, 900L)),
            Row("add and remove", setOf(100L, 900L), setOf(110L, 900L), setOf(110L), setOf(100L)),
            Row("unmanaged role kept", setOf(5L, 100L), emptySet(), emptySet(), setOf(100L)),
            Row("unmanaged role alone", setOf(5L, 6L), emptySet(), emptySet(), emptySet()),
            Row("desired role already held is not granted twice", setOf(100L), setOf(100L, 110L), setOf(110L), emptySet()),
            Row("unmanaged desired role is never added", emptySet(), setOf(5L), emptySet(), emptySet()),
        )
        for (row in rows) {
            val diff = RoleDiff.between(row.current, row.desired, managed)
            assertEquals(row.add, diff.add, "${row.name}: add")
            assertEquals(row.remove, diff.remove, "${row.name}: remove")
        }
    }

    @Test
    fun `an empty diff reports empty`() {
        assertTrue(RoleDiff.between(setOf(100L), setOf(100L), managed).isEmpty)
    }
}
