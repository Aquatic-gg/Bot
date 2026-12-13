package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatsEnvConfigTest {
    private fun load(env: Map<String, String>): Pair<StatsConfig, List<String>> {
        val problems = mutableListOf<String>()
        return StatsEnvConfig.load(env, problems) to problems
    }

    @Test
    fun `nothing set gives the defaults and no tokens`() {
        val (config, problems) = load(emptyMap())

        assertEquals(StatsConfig(60, null, null), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `the interval and both tokens are read and trimmed`() {
        val (config, problems) = load(
            mapOf("STATS_REFRESH_MINUTES" to " 30 ", "BUILTBYBIT_API_TOKEN" to " bbb-token ", "GITHUB_API_TOKEN" to "ghp_example"),
        )

        assertEquals(StatsConfig(30, "bbb-token", "ghp_example"), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `an interval outside 30 to 1440 or not a number is a problem and falls back to the default`() {
        for (bad in listOf("29", "1441", "0", "-5", "soon", "1.5")) {
            val (config, problems) = load(mapOf("STATS_REFRESH_MINUTES" to bad))

            assertEquals(60, config.refreshMinutes, bad)
            assertEquals(listOf("STATS_REFRESH_MINUTES must be a whole number from 30 to 1440"), problems, bad)
        }
        assertEquals(30, load(mapOf("STATS_REFRESH_MINUTES" to "30")).first.refreshMinutes)
        assertEquals(1440, load(mapOf("STATS_REFRESH_MINUTES" to "1440")).first.refreshMinutes)
    }

    @Test
    fun `a token with a space, a line break or a control character is refused and never quoted`() {
        for (bad in listOf("two words", "line\r\nX-Injected: 1", "tab\there", "x".repeat(257))) {
            val (config, problems) = load(mapOf("GITHUB_API_TOKEN" to bad))

            assertNull(config.githubToken)
            assertEquals(1, problems.size, bad)
            assertTrue("GITHUB_API_TOKEN" in problems.single())
            assertFalse(bad in problems.single())
        }
    }

    @Test
    fun `printing the config never shows a token`() {
        val text = StatsConfig(60, "secret-bbb", "secret-gh").toString()

        assertFalse("secret" in text)
        assertEquals("StatsConfig(refreshMinutes=60, builtByBitToken=<redacted>, githubToken=<redacted>)", text)
    }
}
