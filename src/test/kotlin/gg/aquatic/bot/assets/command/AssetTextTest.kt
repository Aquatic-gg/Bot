package gg.aquatic.bot.assets.command

import gg.aquatic.bot.assets.Asset
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFile
import gg.aquatic.bot.assets.AssetKind
import gg.aquatic.bot.assets.download.DownloadResult
import java.net.URI
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssetTextTest {
    private val now = Instant.parse("2026-01-01T00:00:00Z")

    private fun asset(version: String) = Asset(
        id = 9,
        productId = 1,
        title = "Starter",
        description = "",
        version = version,
        kind = AssetKind.CONFIG,
        access = AssetAccess.OPEN,
        unlockMarketplace = null,
        file = AssetFile("k", "f.zip", 1, "a".repeat(64)),
        downloadCount = 0,
        archivedAt = null,
        createdAt = now,
        updatedAt = now,
    )

    @Test
    fun `a line shows the version when there is one and omits the segment when it is blank`() {
        assertTrue(AssetText.line(asset("1.2"), "open").startsWith("**Starter** v1.2, config"))
        assertTrue(AssetText.line(asset(""), "open").startsWith("**Starter**, config"))
        assertFalse(AssetText.line(asset("  "), "open").contains(" v"))
    }

    @Test
    fun `the download link text claims no technical binding to the member`() {
        val text = AssetText.download(DownloadResult.Link(URI("https://files.example/x"), now.plusSeconds(600)), now)

        assertEquals("Your download link expires in 10 minutes. It is meant for you only; don't share it.\n<https://files.example/x>", text)
    }
}
