package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShowcaseEnvConfigTest {
    private fun load(env: Map<String, String>, ticketChannel: Long? = null): Pair<ShowcaseConfig?, List<String>> {
        val problems = mutableListOf<String>()
        return ShowcaseEnvConfig.load(env, problems, ticketChannel) to problems
    }

    @Test
    fun `nothing set leaves the showcase off`() {
        val (config, problems) = load(emptyMap())

        assertNull(config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `a blank value leaves the showcase off`() {
        val (config, problems) = load(mapOf("SHOWCASE_CHANNEL_ID" to "  "))

        assertNull(config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `the channel id is read and trimmed`() {
        val (config, problems) = load(mapOf("SHOWCASE_CHANNEL_ID" to " 42 "), ticketChannel = 7)

        assertEquals(ShowcaseConfig(42), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `a value that is not a positive number is a problem`() {
        listOf("abc", "0", "-5", "1.5").forEach { value ->
            val (config, problems) = load(mapOf("SHOWCASE_CHANNEL_ID" to value))

            assertNull(config, value)
            assertEquals(1, problems.size, value)
        }
    }

    @Test
    fun `the ticket channel cannot be the showcase channel`() {
        val (config, problems) = load(mapOf("SHOWCASE_CHANNEL_ID" to "42"), ticketChannel = 42)

        assertNull(config)
        assertEquals(listOf("SHOWCASE_CHANNEL_ID must not be the ticket channel"), problems)
    }
}
