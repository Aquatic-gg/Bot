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
    fun `tag 1_2_0 does not match a title that names another version or a pre-release`() {
        for (title in listOf("1.2.0.1", "11.2.0", "1.2.01", "x1.2.0", "1.2.0-beta.1", "v1.2.0-rc1", "1.2.0+build5", "1.2.0_b")) {
            assertNull(ChangelogMatch.pick("1.2.0", emptyList(), listOf(update(1, title, 10))), title)
        }
    }

    @Test
    fun `a title that ends the version with punctuation or a space still matches`() {
        for (title in listOf("Crates 1.2.0: fixes", "1.2.0 - Spring", "(v1.2.0)", "Release 1.2.0.")) {
            assertEquals(1L, ChangelogMatch.pick("1.2.0", emptyList(), listOf(update(1, title, 10)))?.updateId, title)
        }
    }

    @Test
    fun `an update posted nearer to the next version belongs to that version, not to 1_2_0`() {
        val versions = listOf(version("1.2.0", 1_000), version("1.2.1", 1_300))
        val updates = listOf(update(7, "Hotfix", 1_290))

        assertNull(ChangelogMatch.pick("1.2.0", versions, updates))
        assertEquals(7L, ChangelogMatch.pick("1.2.1", versions, updates)?.updateId)
    }

    @Test
    fun `the update of 1_2_0 is found beside the update of a later version`() {
        val versions = listOf(version("1.2.0", 1_000), version("1.2.1", 1_300))
        val updates = listOf(update(7, "Hotfix", 1_290), update(6, "Spring", 1_020))

        assertEquals(6L, ChangelogMatch.pick("1.2.0", versions, updates)?.updateId)
    }

    @Test
    fun `an update of 1_2_1 whose title mentions 1_2_0 is not the changelog of 1_2_0`() {
        val versions = listOf(version("1.2.0", 1_000), version("1.2.1", 1_300))
        val hotfix = update(7, "1.2.1: fixes the 1.2.0 crash", 1_290)

        assertNull(ChangelogMatch.pick("1.2.0", versions, listOf(hotfix)))
        assertEquals(7L, ChangelogMatch.pick("1.2.1", versions, listOf(hotfix))?.updateId)
        assertEquals(8L, ChangelogMatch.pick("1.2.0", versions, listOf(hotfix, update(8, "Update 1.2.0", 2_000)))?.updateId)
    }

    @Test
    fun `an update released with 1_3_0 that names 1_2_0 in its title is not the changelog of 1_2_0`() {
        val versions = listOf(version("1.2.0", 1_000), version("1.3.0", 90_000))

        assertNull(ChangelogMatch.pick("1.2.0", versions, listOf(update(9, "1.3.0 - changes since 1.2.0", 90_010))))
    }

    @Test
    fun `an update equally near to two versions belongs to neither`() {
        val versions = listOf(version("1.2.0", 1_000), version("1.2.1", 1_100))
        assertNull(ChangelogMatch.pick("1.2.0", versions, listOf(update(1, "Spring", 1_050))))
    }

    @Test
    fun `a pre-release version does not give its update to the release tag`() {
        val versions = listOf(version("1.2.0-beta.1", 1_000))
        assertNull(ChangelogMatch.pick("1.2.0", versions, listOf(update(1, "Beta", 1_010))))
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
