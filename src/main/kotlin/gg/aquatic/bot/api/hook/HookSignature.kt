package gg.aquatic.bot.api.hook

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The receiver recomputes this over `<timestamp>\n<body>` with the shared secret; the timestamp bounds replay. */
object HookSignature {
    const val TIMESTAMP_HEADER = "X-Bot-Timestamp"
    const val SIGNATURE_HEADER = "X-Bot-Signature"

    fun sign(secret: String, timestampSeconds: Long, body: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal("$timestampSeconds\n$body".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
