package gg.aquatic.bot.stats.fetch

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Fetches a URL a caller derived from staff-typed data, so nothing it names is trusted: https on port 443 only, a host
 * on the caller's allowlist, every address that host resolves to public, the same again at each of at most
 * [MAX_REDIRECTS] redirects, a capped body and one deadline for the whole exchange. The [client] must not follow
 * redirects itself (see [GuardedHttpClient]); this class follows them so it can check every hop.
 */
class GuardedFetcher(
    private val client: HttpClient,
    private val userAgent: String,
    private val resolver: HostResolver = SystemHostResolver,
    private val throttle: HostThrottle = HostThrottle(),
    private val timeout: Duration = 10.seconds,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val retryAfterOf: (host: String, asked: Duration) -> Duration = { _, asked -> asked },
) : Fetcher {
    private val logger = LoggerFactory.getLogger(GuardedFetcher::class.java)

    override suspend fun fetch(request: FetchRequest): FetchResult {
        val host = runCatching { URI(request.url).host }.getOrNull().orEmpty().lowercase()
        val result = try {
            withTimeoutOrNull(timeout) { follow(request) } ?: FetchResult.Timeout
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            FetchResult.Failed(failure::class.java.simpleName.orEmpty())
        }
        log(host, result)
        return result
    }

    private suspend fun follow(request: FetchRequest): FetchResult {
        var current = parse(request.url) ?: return FetchResult.Refused("malformed url")
        val origin = current.host.orEmpty().lowercase()
        var redirects = 0
        while (true) {
            vet(current, request.allowedHosts)?.let { return FetchResult.Refused(it) }
            val host = current.host.lowercase()
            throttle.pausedFor(host)?.let { return FetchResult.Status(HTTP_TOO_MANY_REQUESTS, it) }
            throttle.pace(host)
            val headers = if (host == origin) request.headers else emptyMap()
            when (val exchange = exchange(current, host, headers, request.maxBytes)) {
                is Exchange.Done -> return exchange.result
                is Exchange.Redirect -> {
                    if (++redirects > MAX_REDIRECTS) return FetchResult.Refused("too many redirects")
                    current = exchange.location?.let { resolve(current, it) } ?: return FetchResult.Refused("bad redirect")
                }
            }
        }
    }

    /** The reason [uri] may not be requested, or null when it may. */
    private suspend fun vet(uri: URI, allowedHosts: Set<String>): String? {
        val host = uri.host?.lowercase()
        return when {
            uri.scheme?.lowercase() != "https" -> "not https"
            uri.userInfo != null -> "credentials in url"
            uri.port != -1 && uri.port != HTTPS_PORT -> "port not allowed"
            host.isNullOrEmpty() || host !in allowedHosts -> "host not allowed"
            else -> {
                val addresses = resolver.resolve(host)
                if (addresses.isEmpty()) "host has no address"
                else if (addresses.any { !PublicAddressPolicy.isPublic(it) }) "address not public"
                else null
            }
        }
    }

    private suspend fun exchange(uri: URI, host: String, headers: Map<String, String>, maxBytes: Int): Exchange =
        client.prepareGet(uri.toString()) {
            header(HttpHeaders.UserAgent, userAgent)
            if (headers.keys.none { it.equals(HttpHeaders.Accept, ignoreCase = true) }) header(HttpHeaders.Accept, "application/json")
            headers.forEach { (name, value) -> header(name, value) }
        }.execute { response ->
            val status = response.status.value
            val wait = observe(host, status, response)
            when {
                status in REDIRECTS -> Exchange.Redirect(response.headers[HttpHeaders.Location])
                status !in 200..299 -> Exchange.Done(FetchResult.Status(status, wait))
                (response.contentLength() ?: 0L) > maxBytes -> Exchange.Done(FetchResult.TooLarge)
                else -> Exchange.Done(read(response, status, maxBytes))
            }
        }

    private suspend fun read(response: HttpResponse, status: Int, maxBytes: Int): FetchResult {
        val body = readCapped(response.bodyAsChannel(), maxBytes) ?: return FetchResult.TooLarge
        val headers = KEPT_HEADERS.mapNotNull { name -> response.headers[name]?.let { name to it } }.toMap()
        return FetchResult.Ok(status, body, headers)
    }

    private suspend fun readCapped(channel: ByteReadChannel, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > maxBytes) return null
            out.write(buffer, 0, read)
        }
    }

    /**
     * Pauses [host] when it asked for it or says its quota is spent; returns how long, if it did. A `Retry-After` is passed
     * through [retryAfterOf] before the pause is capped, so a host whose unit is not seconds is read right before it is limited.
     */
    private fun observe(host: String, status: Int, response: HttpResponse): Duration? {
        val now = Instant.ofEpochMilli(nowMillis())
        val rawAsked = RetryAfter.parse(response.headers[HttpHeaders.RetryAfter], now)
        val asked = rawAsked?.let { retryAfterOf(host, it) }
        val wait = when {
            status == HTTP_TOO_MANY_REQUESTS -> asked ?: DEFAULT_RATE_LIMIT_PAUSE
            status == HTTP_UNAVAILABLE -> asked
            response.headers[RATE_LIMIT_REMAINING] == "0" -> asked ?: response.headers[RATE_LIMIT_RESET]?.toLongOrNull()
                ?.let { reset -> (reset - now.epochSecond).coerceAtLeast(0).seconds }
            else -> null
        }
        val capped = wait?.coerceAtMost(HostThrottle.MAX_PAUSE)
        capped?.let { throttle.pauseFor(host, it) }
        if (capped != null) logger.debug("{} answered {} with a wait of {}, paused for {}", host, status, rawAsked ?: "none", capped)
        return capped
    }

    private fun parse(url: String): URI? = try {
        URI(url)
    } catch (_: URISyntaxException) {
        null
    }

    private fun resolve(base: URI, location: String): URI? = try {
        base.resolve(location)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun log(host: String, result: FetchResult) {
        when (result) {
            is FetchResult.Ok -> logger.debug("Fetched {}: status {}", host, result.status)
            is FetchResult.Status -> logger.debug("Fetch of {} answered {}", host, result.code)
            is FetchResult.Refused -> logger.warn("Fetch of {} refused: {}", host, result.reason)
            FetchResult.TooLarge -> logger.warn("Fetch of {} refused: body over the limit", host)
            FetchResult.Timeout -> logger.warn("Fetch of {} timed out", host)
            is FetchResult.Failed -> logger.warn("Fetch of {} failed: {}", host, result.exceptionClass)
        }
    }

    private sealed interface Exchange {
        data class Done(val result: FetchResult) : Exchange

        data class Redirect(val location: String?) : Exchange
    }

    companion object {
        const val MAX_REDIRECTS = 3
        val KEPT_HEADERS = listOf("content-type")

        private const val HTTPS_PORT = 443
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAVAILABLE = 503
        private const val BUFFER_SIZE = 8 * 1024
        private const val RATE_LIMIT_REMAINING = "x-ratelimit-remaining"
        private const val RATE_LIMIT_RESET = "x-ratelimit-reset"
        private val DEFAULT_RATE_LIMIT_PAUSE = 60.seconds
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
