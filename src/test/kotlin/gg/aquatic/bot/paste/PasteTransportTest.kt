package gg.aquatic.bot.paste

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.takeFrom
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals

class PasteTransportTest {
    @Test
    fun `CIO sends raw utf8 once with exact plain content type and accepts matching location and json`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val received = ConcurrentLinkedQueue<List<String>>()
        server.createContext("/post") { exchange ->
            exchange.use {
                received.add(listOf(
                    it.requestMethod,
                    it.requestHeaders.getFirst(HttpHeaders.ContentType),
                    it.requestHeaders.getFirst(HttpHeaders.UserAgent),
                    it.requestBody.readAllBytes().decodeToString(),
                ))
                it.responseHeaders.add(HttpHeaders.Location, "sample")
                val response = """{"key":"sample"}""".encodeToByteArray()
                it.responseHeaders.add(HttpHeaders.ContentType, "application/json")
                it.sendResponseHeaders(201, response.size.toLong())
                it.responseBody.write(response)
            }
        }
        server.start()
        try {
            val loopback = createClientPlugin("Loopback") {
                onRequest { request, _ ->
                    assertEquals("https://api.pastes.dev/post", request.url.buildString())
                    request.url.takeFrom("http://127.0.0.1:${server.address.port}/post")
                }
            }
            val text = "Příliš žluťoučký\n☃"
            HttpClient(CIO) { install(loopback) }.use { client ->
                PastePublisher(client).use { publisher ->
                    assertEquals(PasteResult.Published("sample"), publisher.publish(text))
                }
            }
            assertEquals(listOf("POST", "text/plain", "Aquatic-Discord-Bot/1.0", text), received.single())
        } finally {
            server.stop(0)
        }
    }
}
