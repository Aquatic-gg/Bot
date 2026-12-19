package gg.aquatic.bot.assets.storage

import java.net.URI
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SigV4Test {
    private val access = "AKIAIOSFODNN7EXAMPLE"
    private val secret = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
    private val now = Instant.parse("2013-05-24T00:00:00Z")

    @Test
    fun `reproduces the presigned URL published in the AWS documentation`() {
        val url = SigV4.presign(
            "GET", URI("https://examplebucket.s3.amazonaws.com/test.txt"), "us-east-1", "s3", access, secret, now, Duration.ofSeconds(86400),
        )
        assertEquals(
            "https://examplebucket.s3.amazonaws.com/test.txt?X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request" +
                "&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-SignedHeaders=host" +
                "&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404",
            url.toString(),
        )
    }

    @Test
    fun `reproduces the header authorization published in the AWS documentation`() {
        val headers = SigV4.sign(
            "GET", URI("https://examplebucket.s3.amazonaws.com/test.txt"), "us-east-1", "s3", access, secret, now,
        )
        assertTrue(headers.getValue("Authorization").startsWith("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature="))
        assertEquals("20130524T000000Z", headers.getValue("x-amz-date"))
    }

    @Test
    fun `extra query and signed headers change the signature`() {
        val base = URI("https://examplebucket.s3.amazonaws.com/test.txt")
        fun signature(extra: Map<String, String>) =
            SigV4.presign("GET", base, "us-east-1", "s3", access, secret, now, Duration.ofSeconds(60), extra).query.substringAfter("X-Amz-Signature=")
        assertTrue(signature(emptyMap()) != signature(mapOf("x-aquatic-download" to "a")))
        assertTrue(signature(mapOf("x-aquatic-download" to "a")) != signature(mapOf("x-aquatic-download" to "b")))
    }

    @Test
    fun `encoding follows RFC 3986`() {
        assertEquals("a%20b%2Fc~d-e_f.g%C3%A9", SigV4.encode("a b/c~d-e_f.gé"))
    }
}
