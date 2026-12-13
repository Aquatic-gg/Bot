package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiEnvConfigTest {
    private val base = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
    )
    private val secret = "hook-secret-sentinel-0123456789abcdef"
    private val hook = mapOf("REBUILD_HOOK_URL" to "https://site.example/hooks/rebuild?token=q", "REBUILD_HOOK_SECRET" to secret)

    private fun problems(env: Map<String, String>): List<String> =
        assertFailsWith<ConfigException> { EnvConfig.load(base + env) }.problems

    @Test
    fun `nothing set means no hook and no proxy trust`() {
        val api = EnvConfig.load(base).api

        assertNull(api.rebuildHook)
        assertFalse(api.trustProxy)
    }

    @Test
    fun `a full hook group and proxy trust load`() {
        val api = EnvConfig.load(base + hook + ("HTTP_TRUST_PROXY" to "TRUE")).api

        assertTrue(api.trustProxy)
        assertEquals("https://site.example/hooks/rebuild?token=q", assertNotNull(api.rebuildHook).url)
    }

    @Test
    fun `half a hook group stops the start naming the missing variable`() {
        assertEquals(listOf("REBUILD_HOOK_SECRET is required when REBUILD_HOOK_URL is set"), problems(hook - "REBUILD_HOOK_SECRET"))
        assertEquals(listOf("REBUILD_HOOK_URL is required when REBUILD_HOOK_SECRET is set"), problems(hook - "REBUILD_HOOK_URL"))
    }

    @Test
    fun `a short secret is refused`() {
        val found = problems(hook + ("REBUILD_HOOK_SECRET" to "too-short"))

        assertEquals(listOf("REBUILD_HOOK_SECRET must be at least 32 bytes"), found)
    }

    @Test
    fun `a url with credentials, another scheme or no host is refused`() {
        listOf("https://user:pw@site.example/x", "ftp://site.example/x", "https:///x", "not a url").forEach { url ->
            val found = problems(hook + ("REBUILD_HOOK_URL" to url))

            assertEquals(1, found.size, url)
            assertTrue(found.single().startsWith("REBUILD_HOOK_URL "), url)
        }
    }

    @Test
    fun `an unreadable proxy flag is refused`() {
        assertEquals(listOf("HTTP_TRUST_PROXY must be true or false"), problems(mapOf("HTTP_TRUST_PROXY" to "yes")))
    }

    @Test
    fun `the printed configuration shows the hook host but never the secret, the path or the query`() {
        val config = EnvConfig.load(base + hook)

        val printed = config.toString()

        assertContains(printed, "site.example")
        assertFalse(secret in printed)
        assertFalse("token=q" in printed)
        assertFalse("/hooks/rebuild" in printed)
    }
}
