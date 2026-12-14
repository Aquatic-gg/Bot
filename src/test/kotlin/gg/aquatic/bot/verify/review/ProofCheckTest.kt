package gg.aquatic.bot.verify.review

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProofCheckTest {
    private val url = "https://cdn.discordapp.com/attachments/1/2/proof.png"

    private fun check(
        name: String? = "proof.png",
        type: String? = "image/png",
        size: Long = 1,
        link: String? = url,
    ) = ProofCheck.check(name, type, size, link)

    @Test
    fun `an upload in range of an allowed type from the Discord CDN is accepted`() {
        assertEquals(Proof("proof.png", "image/png", 1, url), check())
        assertNotNull(check(size = 8L * 1024 * 1024))
        listOf("image/jpeg", "image/webp", "application/pdf", "IMAGE/PNG", "image/png; charset=binary").forEach {
            assertNotNull(check(type = it), it)
        }
        assertNotNull(check(link = "https://media.discordapp.net/attachments/1/2/proof.png?ex=1&is=2"))
    }

    @Test
    fun `an empty or oversized file, a foreign type, host or scheme is refused`() {
        assertNull(check(size = 0))
        assertNull(check(size = -4))
        assertNull(check(size = 8L * 1024 * 1024 + 1))
        listOf("text/html", "image/svg+xml", "application/zip", "", null).forEach { assertNull(check(type = it), "$it") }
        listOf(
            "http://cdn.discordapp.com/a.png",
            "https://example.com/a.png",
            "https://cdn.discordapp.com.evil.net/a.png",
            "https://evil.net/cdn.discordapp.com/a.png",
            "https://user@cdn.discordapp.com/a.png",
            "https://cdn.discordapp.com:8443/a.png",
            "https://cdn.discordapp.com/a b.png",
            "ftp://cdn.discordapp.com/a.png",
            "",
            null,
        ).forEach { assertNull(check(link = it), "$it") }
        assertNull(check(link = "https://cdn.discordapp.com/" + "a".repeat(ProofCheck.MAX_URL)))
    }

    @Test
    fun `a file name loses control characters and markdown and falls back when nothing is left`() {
        assertEquals("proofimg.png", check(name = "pro\nof`*img*`.png")?.name)
        assertEquals("proof", check(name = "\n`|`")?.name)
        assertEquals("proof", check(name = null)?.name)
        assertEquals("a b.png", check(name = "  a b.png  ")?.name)
    }

    @Test
    fun `a long name is cut within the limit without leaving half of an emoji`() {
        val emoji = "😀"
        val cut = checkNotNull(check(name = "a".repeat(98) + emoji + emoji)?.name)

        assertEquals("a".repeat(98) + "…", cut)
        assertEquals(ProofCheck.MAX_NAME, checkNotNull(check(name = "b".repeat(500))?.name).length)
    }
}
