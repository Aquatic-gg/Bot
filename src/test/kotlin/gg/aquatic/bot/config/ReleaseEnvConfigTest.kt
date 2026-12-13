package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseEnvConfigTest {
    private val secret = "test-webhook-secret-not-real-0123456789"

    private fun load(env: Map<String, String>, ticket: Long? = null, showcase: Long? = null): Pair<ReleaseConfig?, List<String>> {
        val problems = mutableListOf<String>()
        return ReleaseEnvConfig.load(env, problems, ticket, showcase) to problems
    }

    @Test
    fun `nothing set leaves the announcements off`() {
        val (config, problems) = load(emptyMap())

        assertNull(config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `both variables give the config`() {
        val (config, problems) = load(mapOf("RELEASE_CHANNEL_ID" to " 42 ", "GITHUB_WEBHOOK_SECRET" to secret), ticket = 7, showcase = 8)

        assertEquals(ReleaseConfig(42, secret), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `one without the other fails the start`() {
        val onlyChannel = load(mapOf("RELEASE_CHANNEL_ID" to "42"))
        val onlySecret = load(mapOf("GITHUB_WEBHOOK_SECRET" to secret))

        assertNull(onlyChannel.first)
        assertNull(onlySecret.first)
        assertEquals(1, onlyChannel.second.size)
        assertEquals(1, onlySecret.second.size)
    }

    @Test
    fun `a short secret or one with spaces is a problem that never quotes it`() {
        listOf("short", "$secret with a space", secret.take(31)).forEach { bad ->
            val (config, problems) = load(mapOf("RELEASE_CHANNEL_ID" to "42", "GITHUB_WEBHOOK_SECRET" to bad))

            assertNull(config, bad)
            assertEquals(1, problems.size, bad)
            assertFalse(problems.single().contains(bad), bad)
        }
    }

    @Test
    fun `a channel that is not a positive number is a problem`() {
        listOf("abc", "0", "-5").forEach { value ->
            val (config, problems) = load(mapOf("RELEASE_CHANNEL_ID" to value, "GITHUB_WEBHOOK_SECRET" to secret))

            assertNull(config, value)
            assertEquals(1, problems.size, value)
        }
    }

    @Test
    fun `the release channel cannot be the showcase channel or the ticket channel`() {
        val env = mapOf("RELEASE_CHANNEL_ID" to "42", "GITHUB_WEBHOOK_SECRET" to secret)

        val showcase = load(env, showcase = 42)
        val ticket = load(env, ticket = 42)

        assertNull(showcase.first)
        assertEquals(listOf("RELEASE_CHANNEL_ID must not be the showcase channel"), showcase.second)
        assertNull(ticket.first)
        assertEquals(listOf("RELEASE_CHANNEL_ID must not be the ticket channel"), ticket.second)
    }

    @Test
    fun `the secret is redacted when the config is printed`() {
        assertTrue(!ReleaseConfig(42, secret).toString().contains(secret))
    }
}
