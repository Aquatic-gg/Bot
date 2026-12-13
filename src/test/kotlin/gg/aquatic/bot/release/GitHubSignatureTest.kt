package gg.aquatic.bot.release

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GitHubSignatureTest {
    // The example from GitHub's "Validating webhook deliveries" documentation.
    private val secret = "It's a Secret to Everybody"
    private val body = "Hello, World!".toByteArray()
    private val documented = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17"

    @Test
    fun `the documented example signature is produced and accepted`() {
        assertEquals(documented, GitHubSignature.sign(secret, body))
        assertTrue(GitHubSignature.verify(secret, body, documented))
    }

    @Test
    fun `a missing header or a malformed one is refused`() {
        assertFalse(GitHubSignature.verify(secret, body, null))
        assertFalse(GitHubSignature.verify(secret, body, ""))
        assertFalse(GitHubSignature.verify(secret, body, documented.removePrefix("sha256=")))
        assertFalse(GitHubSignature.verify(secret, body, documented.replace("sha256=", "sha1=")))
        assertFalse(GitHubSignature.verify(secret, body, documented.dropLast(2)))
        assertFalse(GitHubSignature.verify(secret, body, documented + "00"))
    }

    @Test
    fun `upper-case hex is not what GitHub sends and is refused`() {
        assertFalse(GitHubSignature.verify(secret, body, "sha256=" + documented.removePrefix("sha256=").uppercase()))
    }

    @Test
    fun `another body or another secret does not verify`() {
        assertFalse(GitHubSignature.verify(secret, "Hello, World?".toByteArray(), documented))
        assertFalse(GitHubSignature.verify("another secret", body, documented))
    }
}
