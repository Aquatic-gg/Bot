package gg.aquatic.bot.analysis.log

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EnvironmentDetectorTest {
    private data class Row(val line: String, val software: String, val version: String, val minecraft: String?)

    @Test
    fun `the software line of each supported server is read`() {
        val rows = listOf(
            Row("[10:15:02 INFO]: This server is running Paper version 1.21.4-100-main@1a2b3c4 (2025-01-10T10:00:00Z) (Implementing API version 1.21.4-R0.1-SNAPSHOT)", "Paper", "1.21.4-100-main@1a2b3c4", null),
            Row("[14:20:01 INFO]: This server is running CraftBukkit version 4120-Spigot-abcdef1-1234567 (MC: 1.20.4) (Implementing API version 1.20.4-R0.1-SNAPSHOT)", "CraftBukkit", "4120-Spigot-abcdef1-1234567", "1.20.4"),
            Row("[08:30:01 INFO]: This server is running Purpur version 1.21.4-2300-HEAD@5e6f7a8 (MC: 1.21.4) (Implementing API version 1.21.4-R0.1-SNAPSHOT)", "Purpur", "1.21.4-2300-HEAD@5e6f7a8", "1.21.4"),
            Row("[09:00:01 INFO]: This server is running Folia version 1.21.4-6-ver/1.21.4@9f8e7d6 (2025-01-12T08:00:00Z) (Implementing API version 1.21.4-R0.1-SNAPSHOT)", "Folia", "1.21.4-6-ver/1.21.4@9f8e7d6", null),
        )
        for (row in rows) {
            val environment = EnvironmentDetector.detect(listOf(row.line))
            assertEquals(row.software, environment.software, row.line)
            assertEquals(row.version, environment.softwareVersion, row.line)
            assertEquals(row.minecraft, environment.minecraftVersion, row.line)
        }
    }

    @Test
    fun `a log with only the version line gives the Minecraft version and no software`() {
        val environment = EnvironmentDetector.detect(listOf("[10:15:01 INFO]: Starting minecraft server version 1.21.4"))
        assertNull(environment.software)
        assertEquals("1.21.4", environment.minecraftVersion)
        assertEquals(0, environment.pluginCount)
    }

    @Test
    fun `plugins are listed in log order and capped with the remaining count`() {
        val lines = (1..20).map { "[10:15:03 INFO]: [Example$it] Loading server plugin Example$it v1.$it" }
        val environment = EnvironmentDetector.detect(lines)
        assertEquals(20, environment.pluginCount)
        assertEquals((1..15).map { "Example$it 1.$it" }, environment.plugins)
        assertEquals(
            "Example1 1.1, Example2 1.2, Example3 1.3, Example4 1.4, Example5 1.5, Example6 1.6, Example7 1.7, Example8 1.8, " +
                "Example9 1.9, Example10 1.10, Example11 1.11, Example12 1.12, Example13 1.13, Example14 1.14, Example15 1.15 and 5 more",
            environment.toFacts().single().value,
        )
    }

    @Test
    fun `a plugin loaded twice is counted once`() {
        val line = "[10:15:03 INFO]: [ExampleCore] Loading ExampleCore v2.3.0"
        val environment = EnvironmentDetector.detect(listOf(line, line))
        assertEquals(1, environment.pluginCount)
    }
}
