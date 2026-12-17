package gg.aquatic.bot.paste

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory

internal class PastePublisher(client: HttpClient) : AutoCloseable {
    private val http = client.config { followRedirects = false }
    private val logger = LoggerFactory.getLogger(PastePublisher::class.java)
    private val validKey = Regex("[A-Za-z0-9_-]{1,64}")

    // Match the exact single-field response so duplicate keys cannot silently overwrite one another.
    private val keyObject = Regex("""\s*\{\s*"key"\s*:\s*"(${validKey.pattern})"\s*}\s*""")

    suspend fun publish(text: String): PasteResult = try {
        withTimeoutOrNull(5_000L) {
            http.preparePost("https://api.pastes.dev/post") {
                header(HttpHeaders.UserAgent, "Aquatic-Discord-Bot/1.0")
                contentType(ContentType.Text.Plain)
                setBody(text.encodeToByteArray())
            }.execute { response ->
                val result = when (response.status.value) {
                    429 -> PasteResult.RateLimited
                    408 -> PasteResult.Unconfirmed
                    in 400..499 -> PasteResult.Rejected
                    in 200..299 -> readKey(response)?.let(PasteResult::Published) ?: PasteResult.Unconfirmed
                    else -> PasteResult.Unconfirmed
                }
                if (result !is PasteResult.Published) logger.warn("Paste publication unresolved (HTTP {})", response.status.value)
                result
            }
        } ?: PasteResult.Unconfirmed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logger.warn("Paste publication failed ({})", failure.javaClass.simpleName)
        PasteResult.Unconfirmed
    }

    private suspend fun readKey(response: HttpResponse): String? {
        val locations = response.headers.getAll(HttpHeaders.Location)
        val location = locations?.singleOrNull()
        if (locations != null && (location == null || !validKey.matches(location))) return null
        val bytes = response.bodyAsChannel().readRemaining(1025L).readByteArray()
        if (bytes.size > 1024) return null
        val body = bytes.decodeToString(throwOnInvalidSequence = true)
        if (body.isBlank()) return location
        val key = keyObject.matchEntire(body)?.groupValues?.get(1) ?: return null
        return key.takeIf { location == null || location == it }
    }

    override fun close() = http.close()
}
