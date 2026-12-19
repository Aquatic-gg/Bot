package gg.aquatic.bot.assets.storage

import java.net.URI
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** AWS Signature Version 4 for S3-compatible stores: query-string presigning and header signing. */
internal object SigV4 {
    const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
    const val EMPTY_PAYLOAD_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)

    /** [url] must carry no query; [extraQuery] is signed with the request. [signedHeaders] are signed besides `host`. */
    fun presign(
        method: String,
        url: URI,
        region: String,
        service: String = "s3",
        accessKey: String,
        secretKey: String,
        now: Instant,
        ttl: Duration,
        extraQuery: Map<String, String> = emptyMap(),
        signedHeaders: Map<String, String> = emptyMap(),
    ): URI {
        val stamp = STAMP.format(now)
        val scope = scope(now, region, service)
        val headers = canonicalHeaders(url, signedHeaders)
        val names = headers.keys.joinToString(";")
        val query = extraQuery + mapOf(
            "X-Amz-Algorithm" to ALGORITHM,
            "X-Amz-Credential" to "$accessKey/$scope",
            "X-Amz-Date" to stamp,
            "X-Amz-Expires" to ttl.seconds.toString(),
            "X-Amz-SignedHeaders" to names,
        )
        val canonicalQuery = canonicalQuery(query)
        val request = canonicalRequest(method, url, canonicalQuery, headers, UNSIGNED_PAYLOAD)
        val signature = signature(request, stamp, scope, secretKey, now, region, service)
        return URI("${url.scheme}://${url.rawAuthority}${canonicalPath(url)}?$canonicalQuery&X-Amz-Signature=$signature")
    }

    /** Authorization headers for a request with no query and no body ([payloadSha256] is the empty hash for GET, HEAD, DELETE). */
    fun sign(
        method: String,
        url: URI,
        region: String,
        service: String = "s3",
        accessKey: String,
        secretKey: String,
        now: Instant,
        payloadSha256: String = EMPTY_PAYLOAD_SHA256,
    ): Map<String, String> {
        val stamp = STAMP.format(now)
        val scope = scope(now, region, service)
        val headers = canonicalHeaders(url, mapOf("x-amz-content-sha256" to payloadSha256, "x-amz-date" to stamp))
        val names = headers.keys.joinToString(";")
        val request = canonicalRequest(method, url, "", headers, payloadSha256)
        val signature = signature(request, stamp, scope, secretKey, now, region, service)
        return mapOf(
            "x-amz-date" to stamp,
            "x-amz-content-sha256" to payloadSha256,
            "Authorization" to "$ALGORITHM Credential=$accessKey/$scope, SignedHeaders=$names, Signature=$signature",
        )
    }

    fun encode(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            if (c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            ) {
                out.append(c.toChar())
            } else {
                out.append('%').append(HEX[c shr 4].uppercaseChar()).append(HEX[c and 0xF].uppercaseChar())
            }
        }
        return out.toString()
    }

    fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val c = byte.toInt() and 0xFF
            out.append(HEX[c shr 4]).append(HEX[c and 0xF])
        }
        return out.toString()
    }

    private const val HEX = "0123456789abcdef"

    private fun scope(now: Instant, region: String, service: String) = "${DAY.format(now)}/$region/$service/aws4_request"

    private fun canonicalPath(url: URI): String {
        val path = url.path.ifEmpty { "/" }
        return path.split('/').joinToString("/") { encode(it) }
    }

    private fun canonicalQuery(query: Map<String, String>): String =
        query.map { (name, value) -> encode(name) to encode(value) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }

    private fun canonicalHeaders(url: URI, extra: Map<String, String>): TreeMap<String, String> {
        val headers = TreeMap<String, String>()
        val explicitPort = url.port != -1 && !(url.scheme == "https" && url.port == 443) && !(url.scheme == "http" && url.port == 80)
        headers["host"] = if (explicitPort) "${url.host}:${url.port}" else url.host
        for ((name, value) in extra) headers[name.lowercase()] = value.trim().replace(Regex("\\s+"), " ")
        return headers
    }

    private fun canonicalRequest(
        method: String,
        url: URI,
        canonicalQuery: String,
        headers: Map<String, String>,
        payloadHash: String,
    ): String = buildString {
        append(method).append('\n')
        append(canonicalPath(url)).append('\n')
        append(canonicalQuery).append('\n')
        for ((name, value) in headers) append(name).append(':').append(value).append('\n')
        append('\n')
        append(headers.keys.joinToString(";")).append('\n')
        append(payloadHash)
    }

    private fun signature(
        canonicalRequest: String,
        stamp: String,
        scope: String,
        secretKey: String,
        now: Instant,
        region: String,
        service: String,
    ): String {
        val hashed = hex(MessageDigest.getInstance("SHA-256").digest(canonicalRequest.toByteArray(Charsets.UTF_8)))
        val toSign = "$ALGORITHM\n$stamp\n$scope\n$hashed"
        var key = hmac("AWS4$secretKey".toByteArray(Charsets.UTF_8), DAY.format(now))
        key = hmac(key, region)
        key = hmac(key, service)
        key = hmac(key, "aws4_request")
        return hex(hmac(key, toSign))
    }

    private fun hmac(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }
}
