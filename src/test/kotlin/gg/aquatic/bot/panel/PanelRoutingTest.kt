package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.auth.Permission
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PanelRoutingTest {
    private fun screenWith(path: String) = PanelScreen {
        page(path, Permission.DASHBOARD_VIEW) { respondPage("X") {} }
    }

    @Test
    fun `two screens registering the same method and path stop startup`() = testApplication {
        val kit = PanelTestKit { _, _ -> listOf(screenWith("/x"), screenWith("/x")) }
        val client = kit.start(this)

        val failure = assertFailsWith<Throwable> { kit.get(client, "/panel/x") }

        val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue(messages.any { "registered twice" in it }, "unexpected failure: $messages")
    }
}
