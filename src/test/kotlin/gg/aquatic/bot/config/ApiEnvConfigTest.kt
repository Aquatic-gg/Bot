package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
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
        val api = EnvConfig.load(base + hook + ("PANEL_TRUST_PROXY" to "TRUE")).api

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
        assertEquals(listOf("PANEL_TRUST_PROXY must be true or false"), problems(mapOf("PANEL_TRUST_PROXY" to "yes")))
    }

    @Test
    fun `one proxy setting serves the panel and the API, and an unreadable value is reported once`() {
        val withPanel = EnvConfig.load(base + panel + ("PANEL_TRUST_PROXY" to "true"))

        assertTrue(withPanel.api.trustProxy)
        assertTrue(assertNotNull(withPanel.panel).trustProxy)
        assertEquals(listOf("PANEL_TRUST_PROXY must be true or false"), problems(panel + ("PANEL_TRUST_PROXY" to "yes")))
        assertFalse(EnvConfig.load(base + ("HTTP_TRUST_PROXY" to "true")).api.trustProxy)
    }

    private val panel = mapOf(
        "PANEL_BASE_URL" to "https://panel.example",
        "DISCORD_CLIENT_ID" to "987654321",
        "DISCORD_CLIENT_SECRET" to "s3cr3t-value",
        "PANEL_ROLE_PERMISSIONS" to "111:products.manage",
    )
    private val keySecret = "c2VjcmV0LXNlbnRpbmVsLTAxMjM0NTY3ODlhYmNkZWY"
    private val keys = mapOf("BOT_API_KEYS" to "site:$keySecret; next:${"A".repeat(43)}")

    @Test
    fun `service keys load next to the panel, several at once, and the secret decodes`() {
        val serviceKeys = assertNotNull(EnvConfig.load(base + panel + keys).api.serviceKeys)

        assertEquals(setOf("site", "next"), serviceKeys.ids)
        assertContentEquals("secret-sentinel-0123456789abcdef".toByteArray(), serviceKeys.secret("site"))
        assertNull(EnvConfig.load(base + panel).api.serviceKeys)
    }

    @Test
    fun `service keys without the staff mapping stop the start naming BOT_API_KEYS`() {
        val found = problems(keys)

        assertEquals(1, found.size)
        assertTrue(found.single().startsWith("BOT_API_KEYS requires STAFF_ROLE_PERMISSIONS"))
    }

    @Test
    fun `an unreadable staff mapping is the only problem next to service keys`() {
        for (name in listOf("STAFF_ROLE_PERMISSIONS", "PANEL_ROLE_PERMISSIONS")) {
            val found = problems(keys + (name to "111:unknown.key"))

            assertEquals(1, found.size, name)
            assertTrue(found.single().startsWith("$name "), name)
        }
    }

    @Test
    fun `service keys load with the staff mapping and no panel variables`() {
        val config = EnvConfig.load(base + keys + ("STAFF_ROLE_PERMISSIONS" to "111:products.manage"))

        assertNull(config.panel)
        assertEquals(setOf("site", "next"), assertNotNull(config.api.serviceKeys).ids)
        assertTrue(config.warnings.isEmpty())
    }

    @Test
    fun `service keys still load with only the deprecated mapping and warn once`() {
        val config = EnvConfig.load(base + keys + ("PANEL_ROLE_PERMISSIONS" to "111:products.manage"))

        assertNotNull(config.api.serviceKeys)
        assertEquals(1, config.warnings.size)
    }

    @Test
    fun `bad service key entries are named by position and never echo the secret`() {
        val cases = mapOf(
            "Site:$keySecret" to "entry 1 needs an id",
            "site:" to "entry 1 needs a base64url secret",
            "site:not base64!" to "entry 1 needs a base64url secret",
            "site:${"A".repeat(40)}" to "entry 1 has a secret under 32 bytes",
            "site:$keySecret;site:$keySecret" to "entry 2 repeats an id",
            ";" to "lists no key",
            (1..6).joinToString(";") { "k$it:$keySecret" } to "must not list more than 5 keys",
        )
        cases.forEach { (value, expected) ->
            val found = problems(panel + ("BOT_API_KEYS" to value))

            assertEquals(1, found.size, value)
            assertContains(found.single(), expected)
            assertFalse(keySecret in found.single(), value)
        }
    }

    @Test
    fun `the printed configuration shows the key ids but never a secret`() {
        val printed = EnvConfig.load(base + panel + keys).toString()

        assertContains(printed, "site")
        assertFalse(keySecret in printed)
        assertFalse("secret-sentinel" in printed)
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
