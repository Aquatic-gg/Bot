package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyEnvKeysTest {
    private val base = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
    )
    private val keys = mapOf("BOT_API_KEYS" to "site:c2VjcmV0LXNlbnRpbmVsLTAxMjM0NTY3ODlhYmNkZWY")

    @Test
    fun `old panel settings start normally with one warning that names every key and no value`() {
        val old = mapOf(
            "PANEL_BASE_URL" to "https://base-sentinel.example",
            "DISCORD_CLIENT_ID" to "id-sentinel-3",
            "DISCORD_CLIENT_SECRET" to "secret-sentinel-4",
            "PANEL_ROLE_PERMISSIONS" to "role-sentinel-5",
            "PANEL_TRUST_PROXY" to "true",
        )

        val warnings = EnvConfig.load(base + old).warnings

        assertEquals(1, warnings.size)
        val warning = warnings.single()
        old.keys.forEach { assertContains(warning, it) }
        assertFalse(listOf("base-sentinel", "id-sentinel", "secret-sentinel", "role-sentinel").any { it in warning })
    }

    @Test
    fun `no old setting means no warning`() {
        assertTrue(EnvConfig.load(base).warnings.isEmpty())
    }

    @Test
    fun `a blank old setting is not a warning`() {
        assertTrue(EnvConfig.load(base + ("DISCORD_CLIENT_SECRET" to "  ")).warnings.isEmpty())
    }

    @Test
    fun `the old proxy name alone still trusts the proxy and asks for the rename`() {
        val config = EnvConfig.load(base + ("PANEL_TRUST_PROXY" to "true"))

        assertTrue(config.api.trustProxy)
        assertContains(config.warnings.single(), "rename it")
        assertContains(config.warnings.single(), "API_TRUST_PROXY")
    }

    @Test
    fun `the new proxy name wins over the old one and the warning says the old one is ignored`() {
        val config = EnvConfig.load(base + ("API_TRUST_PROXY" to "false") + ("PANEL_TRUST_PROXY" to "true"))

        assertFalse(config.api.trustProxy)
        assertContains(config.warnings.single(), "ignored")
    }

    @Test
    fun `an unreadable old proxy value names the old variable`() {
        val problems = assertFailsWith<ConfigException> { EnvConfig.load(base + ("PANEL_TRUST_PROXY" to "yes")) }.problems

        assertEquals(listOf("PANEL_TRUST_PROXY must be true or false"), problems)
    }

    @Test
    fun `the old mapping alone loads without staff`() {
        val config = EnvConfig.load(base + ("PANEL_ROLE_PERMISSIONS" to "111:products.manage"))

        assertNull(config.staff)
    }

    @Test
    fun `the old mapping with service keys refuses the start and names the rename`() {
        val problems = assertFailsWith<ConfigException> {
            EnvConfig.load(base + keys + ("PANEL_ROLE_PERMISSIONS" to "111:products.manage"))
        }.problems

        assertEquals(1, problems.size)
        assertContains(problems.single(), "STAFF_ROLE_PERMISSIONS")
        assertContains(problems.single(), "PANEL_ROLE_PERMISSIONS")
    }
}
