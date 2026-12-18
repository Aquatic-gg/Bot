package gg.aquatic.bot.config

import gg.aquatic.bot.staff.Permission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StaffEnvConfigTest {
    private val guild = 123456789L

    private class Loaded(val config: StaffConfig?, val problems: List<String>)

    private fun load(vararg env: Pair<String, String>): Loaded {
        val problems = mutableListOf<String>()
        val config = StaffEnvConfig.load(mapOf(*env), guild, problems)
        return Loaded(config, problems)
    }

    @Test
    fun `nothing set leaves staff unconfigured`() {
        val loaded = load()

        assertNull(loaded.config)
        assertTrue(loaded.problems.isEmpty())
    }

    @Test
    fun `the mapping counts as set when readable or not, and not for a blank value or the removed old name`() {
        assertTrue(StaffEnvConfig.isSet(mapOf("STAFF_ROLE_PERMISSIONS" to "nonsense")))
        assertFalse(StaffEnvConfig.isSet(mapOf("PANEL_ROLE_PERMISSIONS" to "111:dashboard.view")))
        assertFalse(StaffEnvConfig.isSet(mapOf("STAFF_ROLE_PERMISSIONS" to "  ")))
        assertFalse(StaffEnvConfig.isSet(emptyMap()))
    }

    @Test
    fun `the variable loads its roles`() {
        val loaded = load("STAFF_ROLE_PERMISSIONS" to "111:dashboard.view,licenses.read")

        assertEquals(setOf(Permission.DASHBOARD_VIEW, Permission.LICENSES_READ), assertNotNull(loaded.config).rolePermissions.getValue(111))
        assertTrue(loaded.problems.isEmpty())
    }

    @Test
    fun `the removed old variable is not read, with or without the new one`() {
        assertNull(load("PANEL_ROLE_PERMISSIONS" to "111:products.manage").config)

        val roles = assertNotNull(load("STAFF_ROLE_PERMISSIONS" to "111:products.manage", "PANEL_ROLE_PERMISSIONS" to "222:dashboard.view").config).rolePermissions
        assertEquals(setOf(111L), roles.keys)
    }

    @Test
    fun `a problem names the variable that was read`() {
        assertTrue(load("STAFF_ROLE_PERMISSIONS" to "111:nope").problems.single().startsWith("STAFF_ROLE_PERMISSIONS entry 1"))
        assertTrue(load("PANEL_ROLE_PERMISSIONS" to "111:nope").problems.isEmpty())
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
    fun `tickets read parses, belongs to the wildcard, and a role without the key does not hold it`() {
        val roles = assertNotNull(load("STAFF_ROLE_PERMISSIONS" to "111:tickets.read;222:audit.read;333:*").config).rolePermissions

        assertEquals(setOf(Permission.TICKETS_READ), roles.getValue(111))
        assertFalse(Permission.TICKETS_READ in roles.getValue(222))
        assertTrue(Permission.TICKETS_READ in roles.getValue(333))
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
