package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StaffEnvConfigTest {
    private val guild = 123456789L

    private class Loaded(val config: StaffConfig?, val problems: List<String>, val warnings: List<String>)

    private fun load(vararg env: Pair<String, String>): Loaded {
        val problems = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val config = StaffEnvConfig.load(mapOf(*env), guild, problems, warnings)
        return Loaded(config, problems, warnings)
    }

    @Test
    fun `nothing set leaves staff unconfigured`() {
        val loaded = load()

        assertNull(loaded.config)
        assertTrue(loaded.problems.isEmpty() && loaded.warnings.isEmpty())
    }

    @Test
    fun `the mapping counts as set for either name, readable or not, and not for a blank value`() {
        assertTrue(StaffEnvConfig.isSet(mapOf("STAFF_ROLE_PERMISSIONS" to "nonsense")))
        assertTrue(StaffEnvConfig.isSet(mapOf("PANEL_ROLE_PERMISSIONS" to "111:dashboard.view")))
        assertFalse(StaffEnvConfig.isSet(mapOf("STAFF_ROLE_PERMISSIONS" to "  ")))
        assertFalse(StaffEnvConfig.isSet(emptyMap()))
    }

    @Test
    fun `the new variable alone loads without a warning`() {
        val loaded = load("STAFF_ROLE_PERMISSIONS" to "111:dashboard.view,licenses.read")

        assertEquals(setOf(Permission.DASHBOARD_VIEW, Permission.LICENSES_READ), assertNotNull(loaded.config).rolePermissions.getValue(111))
        assertTrue(loaded.warnings.isEmpty())
    }

    @Test
    fun `the old variable alone is read and warns once`() {
        val loaded = load("PANEL_ROLE_PERMISSIONS" to "111:products.manage")

        assertEquals(setOf(Permission.PRODUCTS_MANAGE), assertNotNull(loaded.config).rolePermissions.getValue(111))
        assertEquals(1, loaded.warnings.size)
        assertContains(loaded.warnings.single(), "PANEL_ROLE_PERMISSIONS is deprecated")
    }

    @Test
    fun `both set means the new variable wins and one warning says the old one is ignored`() {
        val loaded = load("STAFF_ROLE_PERMISSIONS" to "111:products.manage", "PANEL_ROLE_PERMISSIONS" to "222:dashboard.view")

        val roles = assertNotNull(loaded.config).rolePermissions
        assertEquals(setOf(111L), roles.keys)
        assertEquals(1, loaded.warnings.size)
        assertContains(loaded.warnings.single(), "ignored")
    }

    @Test
    fun `a problem names the variable that was read`() {
        assertTrue(load("STAFF_ROLE_PERMISSIONS" to "111:nope").problems.single().startsWith("STAFF_ROLE_PERMISSIONS entry 1"))
        assertTrue(load("PANEL_ROLE_PERMISSIONS" to "111:nope").problems.single().startsWith("PANEL_ROLE_PERMISSIONS entry 1"))
    }

    @Test
    fun `the wildcard grants every permission including the licenses, punishments and audit keys`() {
        val granted = assertNotNull(load("STAFF_ROLE_PERMISSIONS" to "111:*").config).rolePermissions.getValue(111)

        assertEquals(Permission.entries.toSet(), granted)
        assertTrue(
            granted.containsAll(
                listOf(Permission.LICENSES_READ, Permission.LICENSES_MANAGE, Permission.PUNISHMENTS_MANAGE, Permission.AUDIT_READ),
            ),
        )
    }

    @Test
    fun `bad rows are refused without echoing the raw value`() {
        val cases = listOf(
            "111:unknown.key",
            "abc:dashboard.view",
            "$guild:dashboard.view",
            "111:",
            "111",
            ";",
            "111:dashboard.view;111:sessions.manage",
            (1..51).joinToString(";") { "${1000 + it}:dashboard.view" },
        )
        for (value in cases) {
            val loaded = load("STAFF_ROLE_PERMISSIONS" to value)

            assertNull(loaded.config, value)
            assertEquals(1, loaded.problems.size, value)
            assertFalse("unknown.key" in loaded.problems.single() || "abc" in loaded.problems.single(), value)
        }
    }
}
