package gg.aquatic.bot.api.service

import gg.aquatic.bot.config.ServiceKeys
import java.security.MessageDigest
import java.time.Clock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Checks the HMAC of a write call. The signed text is `v1\n{timestamp}\n{METHOD}\n{path}\n{actor}\n{sha256hex(body)}`,
 * so the signature fixes the route, the acting staff member and the exact body; the timestamp bounds how long a
 * captured call stays usable and [ReplayGuard] closes the rest of that window.
 */
class RequestSignature(private val keys: ServiceKeys, private val clock: Clock) {
    sealed interface Verdict {
        data class Valid(val signature: String) : Verdict

        /** [code] is a short machine reason for the audit entry; it never echoes what the caller sent. */
        data class Rejected(val code: String) : Verdict
    }

    fun verify(
        keyId: String?,
        timestamp: String?,
        actor: String?,
        signature: String?,
        method: String,
        path: String,
        body: ByteArray,
    ): Verdict {
        val secret = keyId?.let(keys::secret) ?: return Verdict.Rejected("unknown_key")
        if (timestamp == null || !TIMESTAMP.matches(timestamp)) return Verdict.Rejected("bad_timestamp")
        if (actor == null || !ACTOR.matches(actor)) return Verdict.Rejected("bad_actor")
        if (signature == null || !HEX.matches(signature)) return Verdict.Rejected("bad_signature")
        if (abs(clock.instant().epochSecond - timestamp.toLong()) > MAX_SKEW_SECONDS) return Verdict.Rejected("stale_timestamp")
        val expected = sign(secret, timestamp, method, path, actor, body)
        val matches = MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), signature.lowercase().toByteArray(Charsets.US_ASCII))
        return if (matches) Verdict.Valid(expected) else Verdict.Rejected("bad_signature")
    }

    companion object {
        const val KEY_HEADER = "X-Bot-Key"
        const val TIMESTAMP_HEADER = "X-Bot-Timestamp"
        const val ACTOR_HEADER = "X-Bot-Actor"
        const val SIGNATURE_HEADER = "X-Bot-Signature"
        const val MAX_SKEW_SECONDS = 60L

        private val TIMESTAMP = Regex("[0-9]{1,12}")
        private val ACTOR = Regex("[0-9]{1,19}")
        private val HEX = Regex("[0-9a-fA-F]{64}")

        fun sign(secret: ByteArray, timestamp: String, method: String, path: String, actor: String, body: ByteArray): String {
            val bodyHash = MessageDigest.getInstance("SHA-256").digest(body).toHex()
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret, "HmacSHA256"))
            return mac.doFinal("v1\n$timestamp\n$method\n$path\n$actor\n$bodyHash".toByteArray(Charsets.UTF_8)).toHex()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
