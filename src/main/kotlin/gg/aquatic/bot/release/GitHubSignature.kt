package gg.aquatic.bot.release

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** GitHub's `X-Hub-Signature-256`: `sha256=` and the lower-case hex HMAC-SHA256 of the raw body under the webhook secret. */
object GitHubSignature {
    const val HEADER = "X-Hub-Signature-256"

    private const val PREFIX = "sha256="
    private val FORMAT = Regex("sha256=[0-9a-f]{64}")

    fun sign(secret: String, body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return PREFIX + mac.doFinal(body).joinToString("") { "%02x".format(it) }
    }

    /** Compares in constant time; a missing or malformed header is refused without computing anything. */
    fun verify(secret: String, body: ByteArray, header: String?): Boolean {
        if (header == null || !FORMAT.matches(header)) return false
        return MessageDigest.isEqual(sign(secret, body).toByteArray(Charsets.US_ASCII), header.toByteArray(Charsets.US_ASCII))
    }
}
