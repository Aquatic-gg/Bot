package gg.aquatic.bot.api.service

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

class SignedBodyTest {
    private fun app(block: suspend (ApplicationCall) -> ByteArray?, test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                routing {
                    post("/body") {
                        val bytes = block(call)
                        if (bytes != null) call.respondText(bytes.size.toString())
                    }
                }
            }
            test()
        }

    @Test
    fun `the default limit refuses 16 KiB plus one byte and accepts 16 KiB`() = app({ SignedBody.read(it) }) {
        assertEquals(HttpStatusCode.OK, client.post("/body") { setBody(ByteArray(16 * 1024)) }.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/body") { setBody(ByteArray(16 * 1024 + 1)) }.status)
    }

    @Test
    fun `a larger limit accepts a body the default refuses and still refuses one over it`() = app({ SignedBody.read(it, 512 * 1024) }) {
        assertEquals(HttpStatusCode.OK, client.post("/body") { setBody(ByteArray(300 * 1024)) }.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/body") { setBody(ByteArray(512 * 1024 + 1)) }.status)
    }
}
