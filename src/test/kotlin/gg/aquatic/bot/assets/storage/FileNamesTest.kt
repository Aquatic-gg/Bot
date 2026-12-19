package gg.aquatic.bot.assets.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FileNamesTest {
    @Test
    fun `path separators never survive`() {
        assertEquals("..a", FileNames.sanitize("../a"))
        assertEquals("ab", FileNames.sanitize("a/b"))
        assertEquals("ab.zip", FileNames.sanitize("a\\b.zip"))
    }

    @Test
    fun `nothing usable is refused`() {
        assertNull(FileNames.sanitize(""))
        assertNull(FileNames.sanitize("   "))
        assertNull(FileNames.sanitize(".."))
        assertNull(FileNames.sanitize("/\u0000"))
    }

    @Test
    fun `long names are cut to 128 characters`() {
        assertEquals(128, FileNames.sanitize("a".repeat(200))?.length)
    }

    @Test
    fun `characters outside the allowed set are dropped`() {
        assertEquals("caf.zip", FileNames.sanitize("café.zip"))
        assertEquals("my pack-1.2_x.zip", FileNames.sanitize("my pack-1.2_x.zip"))
    }
}
