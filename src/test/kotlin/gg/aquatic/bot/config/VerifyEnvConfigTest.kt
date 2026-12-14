package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class VerifyEnvConfigTest {
    private fun load(value: String?, ticket: Long? = 7, showcase: Long? = 8, release: Long? = 9): Pair<VerifyConfig?, List<String>> {
        val problems = mutableListOf<String>()
        val env = if (value == null) emptyMap() else mapOf("VERIFY_REVIEW_CHANNEL_ID" to value)
        return VerifyEnvConfig.load(env, problems, ticket, showcase, release) to problems
    }

    @Test
    fun `unset or blank leaves verification off without a problem`() {
        listOf(null, "", "  ").forEach {
            val (config, problems) = load(it)

            assertNull(config)
            assertEquals(emptyList(), problems)
        }
    }

    @Test
    fun `a free positive channel id gives the config`() {
        val (config, problems) = load(" 42 ")

        assertEquals(VerifyConfig(42), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `an id of the ticket, showcase or release channel is a problem that names the variable and not the value`() {
        listOf("7" to "ticket", "8" to "showcase", "9" to "release").forEach { (value, other) ->
            val (config, problems) = load(value)

            assertNull(config)
            assertEquals(listOf("VERIFY_REVIEW_CHANNEL_ID must not be the $other channel"), problems)
        }
    }

    @Test
    fun `a negative, zero or non numeric id is a problem that names the variable and not the value`() {
        listOf("-1", "0", "abc", "12345678901234567890").forEach {
            val (config, problems) = load(it)

            assertNull(config)
            assertEquals(1, problems.size)
            assertEquals("VERIFY_REVIEW_CHANNEL_ID must be a positive whole number", problems.single())
            assertFalse(problems.single().contains(it))
        }
    }

    @Test
    fun `missing other channels do not clash`() {
        assertEquals(VerifyConfig(7), load("7", ticket = null, showcase = null, release = null).first)
    }
}
