package gg.aquatic.bot.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalysisLimitsTest {
    @Test
    fun `input over the byte limit is cut at the limit and flagged`() {
        val line = "x".repeat(99) + "\n"
        val bytes = line.repeat(3 * 1024 * 1024 / line.length).toByteArray()
        val input = assertNotNull(AnalysisInput.of("big.log", bytes))
        assertTrue(input.truncated)
        assertEquals(AnalysisLimits.MAX_BYTES, input.lines.joinToString("\n").length)
    }

    @Test
    fun `a line of ten thousand characters is cut to the line limit`() {
        val input = assertNotNull(AnalysisInput.of("long.log", ("y".repeat(10_000) + "\nshort").toByteArray()))
        assertEquals(listOf(AnalysisLimits.MAX_LINE, 5), input.lines.map { it.length })
        assertFalse(input.truncated)
        assertTrue(input.incomplete)
    }

    @Test
    fun `more lines than the limit are dropped and flagged`() {
        val input = assertNotNull(AnalysisInput.of("lines.log", "a\n".repeat(AnalysisLimits.MAX_LINES + 10).toByteArray()))
        assertEquals(AnalysisLimits.MAX_LINES, input.lines.size)
        assertTrue(input.truncated)
    }

    @Test
    fun `content with many NUL bytes is rejected as binary`() {
        val bytes = ByteArray(10_000) { if (it % 10 == 0) 0 else 'a'.code.toByte() }
        assertNull(AnalysisInput.of("data.bin", bytes))
    }

    @Test
    fun `carriage returns and invalid UTF-8 do not break reading`() {
        val bytes = "first\r\nsecond ".toByteArray() + byteArrayOf(0xC3.toByte()) + "\r\n".toByteArray()
        val input = assertNotNull(AnalysisInput.of("win.log", bytes))
        assertEquals("first", input.lines[0])
        assertTrue(input.lines[1].startsWith("second "))
    }
}
