package gg.aquatic.bot.release

import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdate
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChangelogMatchTest {
    private fun update(id: Long, title: String, at: Long) = BuiltByBitUpdate(id, 42, title, "m", at)

    private fun version(name: String, at: Long) = BuiltByBitVersion(at, 42, name, at)

    @Test
    fun `a version released with an update picks that update`() {
        val updates = listOf(update(3, "Newest", 5_000), update(2, "Spring", 1_060), update(1, "Old", 100))
        assertEquals(2L, ChangelogMatch.pick("v1.2.0", listOf(version("1.2.0", 1_000)), updates)?.updateId)
    }

    @Test
    fun `an update titled with v1_2_0 matches tag 1_2_0`() {
        assertEquals(1L, ChangelogMatch.pick("1.2.0", emptyList(), listOf(update(1, "Release v1.2.0 is here", 10)))?.updateId)
    }

    @Test
    fun `tag 1_2_0 does not match a title 1_2_0_1 or 11_2_0`() {
        for (title in listOf("1.2.0.1", "11.2.0", "1.2.01", "x1.2.0")) {
            assertNull(ChangelogMatch.pick("1.2.0", emptyList(), listOf(update(1, title, 10))), title)
        }
    }

    @Test
    fun `only updates of other versions give no match`() {
        val updates = listOf(update(2, "1.3.0", 9_000), update(1, "1.1.0", 100))
        assertNull(ChangelogMatch.pick("1.2.0", listOf(version("1.2.0", 1_000)), updates))
    }

    @Test
    fun `an update 11 minutes from the version release does not match but 10 minutes does`() {
        val versions = listOf(version("1.2.0", 1_000))
        assertNull(ChangelogMatch.pick("1.2.0", versions, listOf(update(1, "Spring", 1_661))))
        assertEquals(1L, ChangelogMatch.pick("1.2.0", versions, listOf(update(1, "Spring", 1_600)))?.updateId)
    }

    @Test
    fun `the nearest update wins`() {
        val updates = listOf(update(1, "a", 1_500), update(2, "b", 1_020))
        assertEquals(2L, ChangelogMatch.pick("1.2.0", listOf(version("1.2.0", 1_000)), updates)?.updateId)
    }
}
