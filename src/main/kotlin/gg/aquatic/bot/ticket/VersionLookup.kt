package gg.aquatic.bot.ticket

import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import net.dv8tion.jda.api.utils.data.DataObject
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URISyntaxException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * The latest version a product's version source reports. The source is a URL staff typed, so the answer is a hint and
 * never trusted: the URL must pass the product rules, the request is bounded in time and size, and the text read must
 * look like a version. Anything else, and every failure, is "no answer" and costs the ticket nothing.
 */
class VersionLookup(
    private val client: HttpClient,
    private val clock: Clock = Clock.systemUTC(),
    private val timeout: KotlinDuration = 3.seconds,
) {
    private data class Cached(val version: String?, val expiresAt: Instant)

    private val logger = LoggerFactory.getLogger(VersionLookup::class.java)
    private val cache = ConcurrentHashMap<String, Cached>()

    /** The latest version [source] reports, or null when it is not a valid source, did not answer in time or answered nonsense. */
    suspend fun latest(source: String): String? {
        val now = clock.instant()
        cache[source]?.takeIf { it.expiresAt.isAfter(now) }?.let { return it.version }
        val version = fetch(source)
        remember(source, Cached(version, now.plus(if (version == null) FAILURE_TTL else SUCCESS_TTL)), now)
        return version
    }

    private suspend fun fetch(source: String): String? {
        if (ProductRules.versionSource(source) !is Validation.Valid) return null
        return try {
            withTimeoutOrNull(timeout) {
                client.prepareGet(source) { header(HttpHeaders.Accept, "application/json, text/plain") }.execute { response ->
                    if (!response.status.isSuccess()) return@execute null
                    val bytes = response.bodyAsChannel().readRemaining(MAX_BODY_BYTES + 1L).readByteArray()
                    if (bytes.size > MAX_BODY_BYTES) null else parse(bytes)
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.warn("The version source on {} failed ({})", host(source), failure.javaClass.simpleName)
            null
        }
    }

    private fun remember(source: String, entry: Cached, now: Instant) {
        if (cache.size >= MAX_ENTRIES) {
            cache.values.removeIf { !it.expiresAt.isAfter(now) }
            if (cache.size >= MAX_ENTRIES) cache.clear()
        }
        cache[source] = entry
    }

    private fun host(source: String): String? = try {
        URI(source).host
    } catch (_: URISyntaxException) {
        null
    }

    internal companion object {
        const val MAX_BODY_BYTES = 16 * 1024
        const val MAX_ENTRIES = 256
        val SUCCESS_TTL: Duration = Duration.ofMinutes(30)
        val FAILURE_TTL: Duration = Duration.ofMinutes(5)
        private val VERSION = Regex("[0-9A-Za-z.+_-]{1,64}")

        /** A JSON object's `name` or else `version` string, otherwise the first line; only text shaped like a version is returned. */
        fun parse(bytes: ByteArray): String? {
            val text = String(bytes, Charsets.UTF_8).trim()
            val candidate = if (text.startsWith("{")) fromJson(text) else text.lineSequence().firstOrNull()?.trim()
            return candidate?.takeIf { VERSION.matches(it) }
        }

        private fun fromJson(text: String): String? = try {
            val json = DataObject.fromJson(text)
            json.getString("name", null) ?: json.getString("version", null)
        } catch (_: RuntimeException) {
            null
        }
    }
}
