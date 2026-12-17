package gg.aquatic.bot.paste

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class PastePublisherTest {
    @Test
    fun `only a bounded success key at the fixed endpoint produces a link`() = runBlocking {
        var status = HttpStatusCode.OK
        var body = """{"key":"sample"}"""
        var headers = Headers.Empty
        var requests = 0
        val engine = MockEngine { request ->
            requests++
            assertEquals("https://api.pastes.dev/post", request.url.toString())
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("sample text", request.body.toByteArray().decodeToString())
            respond(body, status, headers)
        }
        HttpClient(engine).use { client ->
            PastePublisher(client).use { publisher ->
                val published = PasteResult.Published("sample")
                assertEquals(published, publisher.publish("sample text"))
                headers = headersOf(HttpHeaders.Location, "sample")
                assertEquals(published, publisher.publish("sample text"))
                body = ""
                assertEquals(published, publisher.publish("sample text"))
                status = HttpStatusCode.TemporaryRedirect
                headers = headersOf(HttpHeaders.Location, "https://example.org")
                assertEquals(PasteResult.Unconfirmed, publisher.publish("sample text"))
                assertEquals(4, requests)
                status = HttpStatusCode.InternalServerError
                assertEquals(PasteResult.Unconfirmed, publisher.publish("sample text"))
                status = HttpStatusCode.TooManyRequests
                assertEquals(PasteResult.RateLimited, publisher.publish("sample text"))
                status = HttpStatusCode.BadRequest
                assertEquals(PasteResult.Rejected, publisher.publish("sample text"))
                status = HttpStatusCode.OK
                body = """{"key":"sample"}"""
                for (location in listOf("other", "https://example.org", "/sample", "../sample", "a".repeat(65))) {
                    headers = headersOf(HttpHeaders.Location, location)
                    assertEquals(PasteResult.Unconfirmed, publisher.publish("sample text"))
                }
                headers = headersOf(HttpHeaders.Location, listOf("sample", "other"))
                assertEquals(PasteResult.Unconfirmed, publisher.publish("sample text"))
                headers = Headers.Empty
                for (invalid in listOf(
                    "", "bad", """{"key":123}""", """{"key":"../unsafe"}""", body + " ".repeat(1024),
                    """{"key":"sample","key":"other"}""",
                )) {
                    body = invalid
                    assertEquals(PasteResult.Unconfirmed, publisher.publish("sample text"))
                }
            }
        }
    }
}
