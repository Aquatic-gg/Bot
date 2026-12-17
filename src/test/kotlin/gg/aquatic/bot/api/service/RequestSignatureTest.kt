package gg.aquatic.bot.api.service

import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.testkit.MutableClock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class RequestSignatureTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val keys = ServiceKeys(
        mapOf(
            "site" to "0123456789abcdef0123456789abcdef".toByteArray(),
            "next" to "fedcba9876543210fedcba9876543210".toByteArray(),
        ),
    )
    private val signature = RequestSignature(keys, clock)

    private val body = """{"slug":"aqua","name":"Aqua","reason":"new product"}""".toByteArray()
    private val path = "/api/v1/admin/products"
    private val actor = "123456789012345678"

    // The body hashes to 0d2a3ead87e78186dc5373734dee924a135ac292944b26f80db88eaf3a74d03a (openssl dgst -sha256); then
    // printf 'v1\n1700000000\nPOST\n/api/v1/admin/products\n123456789012345678\n<that hash>' |
    //   openssl dgst -sha256 -hmac '0123456789abcdef0123456789abcdef'
    private val golden = "fc86d2fbb90b4aef5d9df43430dfe5ee7c535c85370768d13c3247e9d4ea3871"

    private fun verify(
        keyId: String? = "site",
        timestamp: String? = "1700000000",
        actor: String? = this.actor,
        sent: String? = golden,
        method: String = "POST",
        path: String = this.path,
        body: ByteArray = this.body,
    ) = signature.verify(keyId, timestamp, actor, sent, method, path, body)

    @Test
    fun `a signature computed independently with openssl is accepted`() {
        assertEquals(RequestSignature.Verdict.Valid(golden), verify())
    }

    @Test
    fun `upper-case hex is the same signature`() {
        assertEquals(RequestSignature.Verdict.Valid(golden), verify(sent = golden.uppercase()))
    }

    @Test
    fun `each signed part is bound, so changing any one of them is refused`() {
        val refused = RequestSignature.Verdict.Rejected("bad_signature")

        assertEquals(refused, verify(body = body + ' '.code.toByte()))
        assertEquals(refused, verify(actor = "123456789012345679"))
        assertEquals(refused, verify(method = "PUT"))
        assertEquals(refused, verify(path = "/api/v1/admin/products/aqua"))
        assertEquals(refused, verify(timestamp = "1700000001"))
    }

    // The same request signed with the second key's secret, computed with openssl as for the first one above.
    private val goldenNext = "9bb2d67a75210a0bb7778cdc4ff26869f25edc2976ee0a4d8d08c6f91fcc8b4f"

    @Test
    fun `during a rotation the old and the new key both verify their own signatures`() {
        assertEquals(RequestSignature.Verdict.Valid(golden), verify(keyId = "site", sent = golden))
        assertEquals(RequestSignature.Verdict.Valid(goldenNext), verify(keyId = "next", sent = goldenNext))
        assertEquals(RequestSignature.Verdict.Rejected("bad_signature"), verify(keyId = "site", sent = goldenNext))
    }

    @Test
    fun `a key id that is unknown or whose secret differs does not verify`() {
        assertEquals(RequestSignature.Verdict.Rejected("unknown_key"), verify(keyId = "other"))
        assertEquals(RequestSignature.Verdict.Rejected("unknown_key"), verify(keyId = null))
        assertEquals(RequestSignature.Verdict.Rejected("bad_signature"), verify(keyId = "next"))
    }

    @Test
    fun `a timestamp 60 seconds off is accepted and 61 seconds off is refused in both directions`() {
        val later = MutableClock(Instant.ofEpochSecond(1_700_000_060))
        assertEquals(RequestSignature.Verdict.Valid(golden), RequestSignature(keys, later).verify("site", "1700000000", actor, golden, "POST", path, body))
        later.advance(Duration.ofSeconds(1))
        assertEquals(
            RequestSignature.Verdict.Rejected("stale_timestamp"),
            RequestSignature(keys, later).verify("site", "1700000000", actor, golden, "POST", path, body),
        )

        val earlier = MutableClock(Instant.ofEpochSecond(1_699_999_939))
        assertEquals(
            RequestSignature.Verdict.Rejected("stale_timestamp"),
            RequestSignature(keys, earlier).verify("site", "1700000000", actor, golden, "POST", path, body),
        )
    }

    @Test
    fun `malformed headers are refused without reaching the HMAC`() {
        assertEquals(RequestSignature.Verdict.Rejected("bad_timestamp"), verify(timestamp = null))
        assertEquals(RequestSignature.Verdict.Rejected("bad_timestamp"), verify(timestamp = "17e9"))
        assertEquals(RequestSignature.Verdict.Rejected("bad_actor"), verify(actor = null))
        assertEquals(RequestSignature.Verdict.Rejected("bad_actor"), verify(actor = "12 3"))
        assertEquals(RequestSignature.Verdict.Rejected("bad_signature"), verify(sent = null))
        assertEquals(RequestSignature.Verdict.Rejected("bad_signature"), verify(sent = golden.dropLast(1)))
        assertEquals(RequestSignature.Verdict.Rejected("bad_signature"), verify(sent = "z".repeat(64)))
    }
}
