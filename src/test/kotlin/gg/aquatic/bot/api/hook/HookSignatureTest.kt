package gg.aquatic.bot.api.hook

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class HookSignatureTest {
    private val secret = "rebuild-hook-secret-0123456789abcdef"
    private val body = """{"event":"registry.changed"}"""

    @Test
    fun `the signature is the HMAC-SHA256 of timestamp, newline and body, as computed independently with openssl`() {
        // printf '1700000000\n{"event":"registry.changed"}' | openssl dgst -sha256 -hmac 'rebuild-hook-secret-0123456789abcdef'
        assertEquals(
            "ff5acc5fc09761f9741f36f29bc085f11562c482d2acc6873737423e002c681d",
            HookSignature.sign(secret, 1_700_000_000, body),
        )
    }

    @Test
    fun `another timestamp gives another signature, so a captured request cannot be replayed with a fresh time`() {
        assertNotEquals(HookSignature.sign(secret, 1_700_000_000, body), HookSignature.sign(secret, 1_700_000_001, body))
    }
}
