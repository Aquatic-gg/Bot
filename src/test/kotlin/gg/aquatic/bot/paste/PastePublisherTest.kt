package gg.aquatic.bot.paste

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PastePublisherTest {
    @Test
    fun `only a bounded success key at the fixed endpoint produces a link`() = runBlocking {
        var status = HttpStatusCode.OK
        var body = """{"key":"sample"}"""
        var requests = 0
        val engine = MockEngine { request ->
            requests++
            assertEquals("https://api.pastes.dev/post", request.url.toString())
            assertEquals(HttpMethod.Put, request.method)
            assertEquals("sample text", request.body.toByteArray().decodeToString())
            respond(body, status, headersOf(HttpHeaders.Location, "https://example.org"))
        }
        HttpClient(engine).use { client ->
            PastePublisher(client).use { publisher ->
                assertEquals("https://pastes.dev/sample", publisher.publish("sample text"))
                status = HttpStatusCode.TemporaryRedirect
                assertNull(publisher.publish("sample text"))
                assertEquals(2, requests)
                status = HttpStatusCode.InternalServerError
                assertNull(publisher.publish("sample text"))
                status = HttpStatusCode.OK
                for (invalid in listOf("bad", """{"key":123}""", """{"key":"../unsafe"}""", body + " ".repeat(1024))) {
                    body = invalid
                    assertNull(publisher.publish("sample text"))
                }
            }
        }
    }
}
