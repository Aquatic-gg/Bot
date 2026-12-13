package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanelEnvConfigTest {
    private val base = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
    )
    private val panel = mapOf(
        "PANEL_BASE_URL" to "https://panel.example",
        "DISCORD_CLIENT_ID" to "987654321",
        "DISCORD_CLIENT_SECRET" to "s3cr3t-value",
        "PANEL_ROLE_PERMISSIONS" to "111:dashboard.view,sessions.manage;222:*",
    )
    private val valid = base + panel

    private fun problems(env: Map<String, String>): List<String> =
        assertFailsWith<ConfigException> { EnvConfig.load(env) }.problems

    @Test
    fun `no panel variables leave the panel disabled and the rest loads`() {
        val config = EnvConfig.load(base)

        assertNull(config.panel)
        assertEquals(123456789L, config.guildId)
    }

    @Test
    fun `a full group loads the panel`() {
        val config = assertNotNull(EnvConfig.load(valid).panel)

        assertEquals("https://panel.example", config.origin)
        assertEquals("https://panel.example/panel/auth/callback", config.redirectUri)
        assertTrue(config.https)
        assertFalse(config.trustProxy)
        assertEquals(setOf(Permission.DASHBOARD_VIEW, Permission.SESSIONS_MANAGE), config.rolePermissions.getValue(111))
        assertEquals(Permission.entries.toSet(), config.rolePermissions.getValue(222))
    }

    @Test
    fun `a partly set group names exactly the missing variables`() {
        for (missing in panel.keys - "PANEL_ROLE_PERMISSIONS") {
            val problems = problems(valid - missing)

            assertEquals(listOf(missing), problems.map { it.substringBefore(' ') }, missing)
        }
    }

    @Test
    fun `a panel without the staff mapping names STAFF_ROLE_PERMISSIONS`() {
        assertEquals(
            listOf("STAFF_ROLE_PERMISSIONS is required when the panel is configured"),
            problems(valid - "PANEL_ROLE_PERMISSIONS"),
        )
    }

    @Test
    fun `an unreadable mapping does not hide the problems of the other panel variables`() {
        val env = valid + mapOf(
            "PANEL_ROLE_PERMISSIONS" to "111:unknown.key",
            "PANEL_BASE_URL" to "ftp://panel.example",
            "DISCORD_CLIENT_ID" to "abc",
        )

        val names = problems(env).map { it.substringBefore(' ') }

        assertEquals(setOf("PANEL_ROLE_PERMISSIONS", "PANEL_BASE_URL", "DISCORD_CLIENT_ID"), names.toSet())
        assertEquals(3, names.size)
    }

    @Test
    fun `the staff mapping alone leaves the panel disabled`() {
        val config = EnvConfig.load(base + ("STAFF_ROLE_PERMISSIONS" to "111:products.manage"))

        assertNull(config.panel)
        assertNotNull(config.staff)
    }

    @Test
    fun `the panel takes its roles from the staff mapping`() {
        val env = valid - "PANEL_ROLE_PERMISSIONS" + ("STAFF_ROLE_PERMISSIONS" to "111:dashboard.view")

        val config = EnvConfig.load(env)

        assertEquals(setOf(Permission.DASHBOARD_VIEW), assertNotNull(config.panel).rolePermissions.getValue(111))
    }

    @Test
    fun `a blank group variable counts as missing`() {
        val problems = problems(valid + ("DISCORD_CLIENT_ID" to "  "))

        assertEquals(listOf("DISCORD_CLIENT_ID"), problems.map { it.substringBefore(' ') })
    }

    @Test
    fun `bad role permission rows are named without the raw value`() {
        val cases = listOf(
            "111:unknown.key",
            "abc:dashboard.view",
            "123456789:dashboard.view",
            "111:",
            "111",
            ";",
            " ; ;",
            "111:dashboard.view;111:sessions.manage",
            (1..51).joinToString(";") { "${1000 + it}:dashboard.view" },
        )
        for (value in cases) {
            val problems = problems(valid + ("PANEL_ROLE_PERMISSIONS" to value))

            assertEquals(1, problems.size, value)
            assertTrue(problems.single().startsWith("PANEL_ROLE_PERMISSIONS "), value)
            assertFalse("unknown.key" in problems.single() || "abc" in problems.single(), value)
        }
    }

    @Test
    fun `a bad role entry reports its index`() {
        val problems = problems(valid + ("PANEL_ROLE_PERMISSIONS" to "111:dashboard.view;222:nope"))

        assertTrue("entry 2" in problems.single())
    }

    @Test
    fun `base url accepts origins and rejects everything else`() {
        val accepted = listOf("https://panel.example", "https://panel.example/", "http://localhost:8080", "http://127.0.0.1", "http://[::1]:9000")
        for (url in accepted) {
            assertNotNull(EnvConfig.load(valid + ("PANEL_BASE_URL" to url)).panel, url)
        }
        val rejected = listOf(
            "http://panel.example",
            "https://x/path",
            "https://x?q=1",
            "https://x/#frag",
            "https://user@x",
            "ftp://x",
            "panel.example",
            "https://",
        )
        for (url in rejected) {
            val problems = problems(valid + ("PANEL_BASE_URL" to url))

            assertEquals(listOf("PANEL_BASE_URL"), problems.map { it.substringBefore(' ') }, url)
        }
    }

    @Test
    fun `base url is normalised to what a browser sends as Origin`() {
        val cases = mapOf(
            "https://Panel.Example" to "https://panel.example",
            "HTTPS://PANEL.EXAMPLE:443/" to "https://panel.example",
            "https://panel.example:8443" to "https://panel.example:8443",
            "http://LOCALHOST:80" to "http://localhost",
            "http://localhost:8080" to "http://localhost:8080",
            "http://[::1]:9000" to "http://[::1]:9000",
        )
        for ((raw, origin) in cases) {
            val config = assertNotNull(EnvConfig.load(valid + ("PANEL_BASE_URL" to raw)).panel, raw)

            assertEquals(origin, config.origin, raw)
        }
    }

    @Test
    fun `client id and secret are validated`() {
        for (id in listOf("abc", "0", "-3")) {
            assertEquals(listOf("DISCORD_CLIENT_ID"), problems(valid + ("DISCORD_CLIENT_ID" to id)).map { it.substringBefore(' ') }, id)
        }
        for (secret in listOf("has space", "x".repeat(129))) {
            val problems = problems(valid + ("DISCORD_CLIENT_SECRET" to secret))

            assertEquals(listOf("DISCORD_CLIENT_SECRET"), problems.map { it.substringBefore(' ') })
            assertFalse(problems.any { secret in it })
        }
    }

    @Test
    fun `trust proxy defaults to false and rejects other values`() {
        assertTrue(assertNotNull(EnvConfig.load(valid + ("PANEL_TRUST_PROXY" to "true")).panel).trustProxy)
        assertEquals(listOf("PANEL_TRUST_PROXY"), problems(valid + ("PANEL_TRUST_PROXY" to "yes")).map { it.substringBefore(' ') })
    }

    @Test
    fun `an https panel without trust proxy is flagged for the startup warning`() {
        val plain = assertNotNull(EnvConfig.load(valid).panel)
        val trusted = assertNotNull(EnvConfig.load(valid + ("PANEL_TRUST_PROXY" to "true")).panel)
        val local = assertNotNull(EnvConfig.load(valid + ("PANEL_BASE_URL" to "http://localhost:8080")).panel)

        assertTrue(plain.proxyLikelyUntrusted)
        assertFalse(trusted.proxyLikelyUntrusted)
        assertFalse(local.proxyLikelyUntrusted)
    }

    @Test
    fun `bot config string form hides the client secret`() {
        val text = EnvConfig.load(valid).toString()

        assertFalse("s3cr3t-value" in text)
        assertFalse("token-sentinel-1" in text)
    }
}
