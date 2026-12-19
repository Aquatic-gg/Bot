package gg.aquatic.bot.assets.storage

import gg.aquatic.bot.config.AssetStorageConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * An S3-compatible bucket reached through the configured endpoint only, so no request target ever comes from user input.
 * Live acceptance of the presigned PUT headers and the `x-aquatic-download` query parameter is NOT_VERIFIED on a real provider.
 */
class S3AssetStorage(
    private val config: AssetStorageConfig,
    private val maxBytes: Long,
    private val http: HttpClient = HttpClient(CIO) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 30_000
            requestTimeoutMillis = 600_000
        }
    },
    private val clock: Clock = Clock.systemUTC(),
) : AssetStorage, AutoCloseable {
    private val logger = LoggerFactory.getLogger(S3AssetStorage::class.java)

    override suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget? {
        if (size !in 1..maxBytes || !SHA256.matches(sha256)) return null
        val checksum = Base64.getEncoder().encodeToString(sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val now = clock.instant()
        val url = SigV4.presign(
            "PUT", objectUrl(key), config.region, "s3", config.accessKey, config.secretKey, now, ttl,
            signedHeaders = mapOf("content-length" to size.toString(), "x-amz-checksum-sha256" to checksum),
        )
        return UploadTarget(url, mapOf("x-amz-checksum-sha256" to checksum, "Content-Type" to contentType), now.plus(ttl))
    }

    override suspend fun verify(key: String, size: Long, sha256: String): StoredCheck {
        val limit = minOf(size, maxBytes) + 1
        val outcome = try {
            withContext(Dispatchers.IO) { read(key, limit) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Asset verification failed ({})", failure.javaClass.simpleName)
            return StoredCheck.UNAVAILABLE
        }
        return when (outcome) {
            is Read.Missing -> StoredCheck.MISSING
            is Read.Failed -> StoredCheck.UNAVAILABLE
            is Read.Done -> if (outcome.size == size && outcome.sha256 == sha256) {
                StoredCheck.OK
            } else {
                delete(key)
                StoredCheck.MISMATCH
            }
        }
    }

    override fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI = SigV4.presign(
        "GET", objectUrl(key), config.region, "s3", config.accessKey, config.secretKey, clock.instant(), ttl,
        extraQuery = mapOf(
            "response-content-disposition" to "attachment; filename*=UTF-8''${SigV4.encode(fileName)}",
            "x-aquatic-download" to downloadId.toString(),
        ),
    )

    override suspend fun delete(key: String): Boolean = try {
        val url = objectUrl(key)
        val headers = SigV4.sign("DELETE", url, config.region, "s3", config.accessKey, config.secretKey, clock.instant())
        val status = withContext(Dispatchers.IO) {
            http.request(url.toString()) {
                method = HttpMethod.Delete
                headers.forEach { (name, value) -> header(name, value) }
            }.status
        }
        (status.value in 200..299 || status == HttpStatusCode.NotFound).also {
            if (!it) logger.warn("Asset delete refused (HTTP {})", status.value)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logger.warn("Asset delete failed ({})", failure.javaClass.simpleName)
        false
    }

    override fun close() = http.close()

    private suspend fun read(key: String, limit: Long): Read {
        val url = objectUrl(key)
        val headers = SigV4.sign("GET", url, config.region, "s3", config.accessKey, config.secretKey, clock.instant())
        return http.prepareGet(url.toString()) { headers.forEach { (name, value) -> header(name, value) } }.execute { response ->
            when {
                response.status == HttpStatusCode.NotFound -> Read.Missing
                response.status != HttpStatusCode.OK -> {
                    logger.warn("Asset read refused (HTTP {})", response.status.value)
                    Read.Failed
                }
                else -> {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(BUFFER)
                    var total = 0L
                    while (total < limit) {
                        val read = channel.readAvailable(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        total += read
                    }
                    Read.Done(total, SigV4.hex(digest.digest()))
                }
            }
        }
    }

    private fun objectUrl(key: String): URI {
        val endpoint = URI(config.endpoint)
        val port = if (endpoint.port == -1) "" else ":${endpoint.port}"
        val path = key.split('/').joinToString("/") { SigV4.encode(it) }
        return if (config.pathStyle) {
            URI("${endpoint.scheme}://${endpoint.host}$port/${SigV4.encode(config.bucket)}/$path")
        } else {
            URI("${endpoint.scheme}://${config.bucket}.${endpoint.host}$port/$path")
        }
    }

    private sealed interface Read {
        data object Missing : Read
        data object Failed : Read
        data class Done(val size: Long, val sha256: String) : Read
    }

    private companion object {
        const val BUFFER = 64 * 1024
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
