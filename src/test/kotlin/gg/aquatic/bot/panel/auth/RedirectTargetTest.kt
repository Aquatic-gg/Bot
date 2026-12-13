package gg.aquatic.bot.panel.auth

import kotlin.test.Test
import kotlin.test.assertEquals

class RedirectTargetTest {
    @Test
    fun `plain panel paths are kept`() {
        listOf("/panel", "/panel/", "/panel/sessions", "/panel/sessions/", "/panel/a.b/c_d-e~f").forEach {
            assertEquals(it, RedirectTarget.sanitize(it), it)
        }
    }

    @Test
    fun `anything that could leave the panel falls back to the panel`() {
        val rejected = listOf(
            "//evil.example",
            "/\\evil.example",
            "https://evil.example",
            "/panel/../health",
            "/panel/./sessions",
            "/panel/%2e%2e",
            "/other",
            "/panelx",
            "/panel?x=1",
            "/panel#frag",
            "/panel\r\nX: y",
            "/panel/sessions\n",
            "",
            "/panel/" + "a".repeat(200),
        )

        rejected.forEach { assertEquals("/panel", RedirectTarget.sanitize(it), it) }
    }

    @Test
    fun `a missing target falls back to the panel`() {
        assertEquals("/panel", RedirectTarget.sanitize(null))
    }

    @Test
    fun `a path of exactly 200 characters is kept`() {
        val path = "/panel/" + "a".repeat(193)

        assertEquals(path, RedirectTarget.sanitize(path))
    }
}
