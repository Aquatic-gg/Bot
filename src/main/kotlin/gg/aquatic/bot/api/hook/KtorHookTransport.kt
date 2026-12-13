package gg.aquatic.bot.api.hook

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

class KtorHookTransport : HookTransport {
    // A redirect would carry the signed request to a host nobody configured.
    private val client = HttpClient(CIO) {
        followRedirects = false
        expectSuccess = false
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: String): Int =
        client.post(url) {
            contentType(ContentType.Application.Json)
            headers.forEach { (name, value) -> header(name, value) }
            setBody(body)
        }.status.value

    override fun close() = client.close()
}
