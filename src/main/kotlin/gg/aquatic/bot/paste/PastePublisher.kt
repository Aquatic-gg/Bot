package gg.aquatic.bot.paste

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.preparePut
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory

internal class PastePublisher(client: HttpClient) : AutoCloseable {
    private val http = client.config { followRedirects = false }
    private val logger = LoggerFactory.getLogger(PastePublisher::class.java)
    private val validKey = Regex("[A-Za-z0-9_-]{1,64}")

    suspend fun publish(text: String): String? = try {
        withTimeoutOrNull(5_000L) {
            http.preparePut("https://api.pastes.dev/post") {
                header(HttpHeaders.UserAgent, "Aquatic-Discord-Bot/1.0")
                contentType(ContentType.Text.Plain)
                setBody(text)
            }.execute { response ->
                if (response.status.value !in 200..299) return@execute null
                val bytes = response.bodyAsChannel().readRemaining(1025L).readByteArray()
                if (bytes.size > 1024) return@execute null
                val result = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
                val key = result?.get("key") as? JsonPrimitive ?: return@execute null
                if (!key.isString || !validKey.matches(key.content)) return@execute null
                "https://pastes.dev/${key.content}"
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logger.warn("Paste publication failed ({})", failure.javaClass.simpleName)
        null
    }

    override fun close() = http.close()
}
