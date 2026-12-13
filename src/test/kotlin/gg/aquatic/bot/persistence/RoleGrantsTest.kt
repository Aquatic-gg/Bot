package gg.aquatic.bot.persistence

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RoleGrantsTest {
    @Test
    fun `identifiers are double quoted and a quote is doubled`() {
        assertEquals("\"public\"", RoleGrants.quote("public"))
        assertEquals("\"a\"\"b\"", RoleGrants.quote("a\"b"))
    }

    @Test
    fun `the grants give data access, take the audit rewrite rights and keep the purge function`() {
        val statements = RoleGrants.grantStatements("public", "bot_app")

        assertTrue("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA \"public\" TO \"bot_app\"" in statements)
        assertTrue("REVOKE TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA \"public\" FROM \"bot_app\"" in statements)
        val revokeAudit = statements.indexOf("REVOKE UPDATE, DELETE ON \"public\".\"audit_log\" FROM \"bot_app\"")
        assertTrue(revokeAudit > statements.indexOf("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA \"public\" TO \"bot_app\""))
        assertTrue("GRANT EXECUTE ON FUNCTION \"public\".audit_log_purge(integer) TO \"bot_app\"" in statements)
    }

    @Test
    fun `a role name that is not a plain identifier is refused`() {
        for (name in listOf("", "bot app", "bot\"", "bot;", "1bot")) {
            assertFailsWith<IllegalArgumentException>(name) { RoleGrants.grantStatements("public", name) }
        }
    }
}
