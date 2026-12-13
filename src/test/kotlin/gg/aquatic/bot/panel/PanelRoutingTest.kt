package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.auth.Permission
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PanelRoutingTest {
    private fun screenWith(path: String) = PanelScreen {
        page(path, Permission.DASHBOARD_VIEW) { respondPage("X") {} }
    }

    private fun failureMessages(failure: Throwable) = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()

    @Test
    fun `two screens registering the same method and path stop startup`() = testApplication {
        val kit = PanelTestKit { _, _ -> listOf(screenWith("/x"), screenWith("/x")) }
        val client = kit.start(this)

        val failure = assertFailsWith<Throwable> { kit.get(client, "/panel/x") }

        val messages = failureMessages(failure)
        assertTrue(messages.any { "registered twice" in it }, "unexpected failure: $messages")
    }

    private fun assertSameRoute(first: String, second: String) = testApplication {
        val kit = PanelTestKit { _, _ -> listOf(screenWith(first), screenWith(second)) }
        val client = kit.start(this)

        val failure = assertFailsWith<Throwable>("$first and $second") { kit.get(client, "/panel/x") }

        val messages = failureMessages(failure)
        assertTrue(messages.any { "registered twice" in it }, "unexpected failure for $first and $second: $messages")
    }

    @Test
    fun `a path without its leading slash is the same route`() = assertSameRoute("x", "/x")

    @Test
    fun `a path with its leading slash first is the same route`() = assertSameRoute("/x", "x")

    @Test
    fun `static files do not escape their folder`() = testApplication {
        val client = PanelTestKit().start(this)

        assertEquals(HttpStatusCode.OK, client.get("/panel/static/panel.css").status)
        for (path in listOf(
            "/panel/static/..%2f..%2fgg/aquatic/bot/panel/Panel.class",
            "/panel/static/%2e%2e%2fgg%2faquatic%2fbot%2fpanel%2fPanel.class",
            "/panel/static/..%5c..%5cgg/aquatic/bot/panel/Panel.class",
            "/panel/static/..%2fstatic%2f..%2f..%2fapplication.conf",
        )) {
            assertEquals(HttpStatusCode.NotFound, client.get(path).status, path)
        }
    }
}
