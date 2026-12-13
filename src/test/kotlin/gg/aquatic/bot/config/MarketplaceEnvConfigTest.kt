package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarketplaceEnvConfigTest {
    private fun load(env: Map<String, String>): Pair<MarketplaceConfig, List<String>> {
        val problems = mutableListOf<String>()
        return MarketplaceEnvConfig.load(env, problems) to problems
    }

    @Test
    fun `nothing set gives a 15 minute poll and the Private scheme`() {
        val (config, problems) = load(emptyMap())

        assertEquals(MarketplaceConfig(15, "Private"), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `both variables are read and trimmed, the poll range ends included`() {
        assertEquals(MarketplaceConfig(5, "Bearer"), load(mapOf("BUILTBYBIT_POLL_MINUTES" to " 5 ", "BUILTBYBIT_AUTH_SCHEME" to " Bearer ")).first)
        assertEquals(1440, load(mapOf("BUILTBYBIT_POLL_MINUTES" to "1440")).first.pollMinutes)
    }

    @Test
    fun `a poll interval outside 5 to 1440 names the variable, never its value, and falls back to the default`() {
        for (bad in listOf("4", "1441", "0", "-1", "often", "7.5")) {
            val (config, problems) = load(mapOf("BUILTBYBIT_POLL_MINUTES" to bad))

            assertEquals(15, config.pollMinutes, bad)
            assertEquals(listOf("BUILTBYBIT_POLL_MINUTES must be a whole number from 5 to 1440"), problems, bad)
        }
    }

    @Test
    fun `a scheme that is not letters, or too long, names the variable and never quotes the value`() {
        for (bad in listOf("Pri vate", "Private\r\nX-Injected: 1", "Priv4te", "x".repeat(21))) {
            val (config, problems) = load(mapOf("BUILTBYBIT_AUTH_SCHEME" to bad))

            assertEquals("Private", config.authScheme)
            assertEquals(1, problems.size, bad)
            assertTrue("BUILTBYBIT_AUTH_SCHEME" in problems.single())
            assertFalse(bad in problems.single())
        }
    }
}
