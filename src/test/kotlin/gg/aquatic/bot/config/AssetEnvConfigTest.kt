package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssetEnvConfigTest {
    private val full = mapOf(
        "ASSET_STORAGE_ENDPOINT" to "https://s3.example.com",
        "ASSET_STORAGE_REGION" to "eu-central-1",
        "ASSET_STORAGE_BUCKET" to "aquatic-assets",
        "ASSET_STORAGE_ACCESS_KEY" to "AKIDEXAMPLE",
        "ASSET_STORAGE_SECRET_KEY" to "super-secret-value",
    )

    private fun load(env: Map<String, String>): Pair<AssetConfig, List<String>> {
        val problems = mutableListOf<String>()
        return AssetEnvConfig.load(env, problems) to problems
    }

    @Test
    fun `nothing set disables the storage and keeps the defaults`() {
        val (config, problems) = load(emptyMap())

        assertEquals(AssetConfig(null, 256L * 1024 * 1024, 300), config)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `a full group is read, trimmed and path style defaults to true`() {
        val (config, problems) = load(full + ("ASSET_STORAGE_ENDPOINT" to " https://s3.example.com/ "))

        assertEquals(AssetStorageConfig("https://s3.example.com", "eu-central-1", "aquatic-assets", "AKIDEXAMPLE", "super-secret-value", true), config.storage)
        assertEquals(emptyList(), problems)
        assertFalse(load(full + ("ASSET_STORAGE_PATH_STYLE" to "false")).first.storage?.pathStyle ?: true)
    }

    @Test
    fun `a partial group names every missing variable and gives no storage`() {
        for (missing in full.keys) {
            val (config, problems) = load(full - missing)

            assertNull(config.storage, missing)
            assertEquals(1, problems.size, missing)
            assertTrue(missing in problems.single(), missing)
        }
    }

    @Test
    fun `an endpoint that is not plain https is refused`() {
        for (bad in listOf("http://s3.example.com", "https://user:pw@s3.example.com", "https://s3.example.com/bucket", "https://s3.example.com?x=1", "ftp://x", "not a url")) {
            val (config, problems) = load(full + ("ASSET_STORAGE_ENDPOINT" to bad))

            assertNull(config.storage, bad)
            assertEquals(1, problems.size, bad)
            assertTrue("ASSET_STORAGE_ENDPOINT" in problems.single())
            assertFalse(bad in problems.single(), bad)
        }
    }

    @Test
    fun `the link lifetime must be 60 to 900 seconds`() {
        for (bad in listOf("59", "901", "0", "-1", "soon")) {
            val (config, problems) = load(mapOf("ASSET_LINK_TTL_SECONDS" to bad))

            assertEquals(300, config.linkTtlSeconds, bad)
            assertEquals(listOf("ASSET_LINK_TTL_SECONDS must be a whole number from 60 to 900"), problems, bad)
        }
        assertEquals(60, load(mapOf("ASSET_LINK_TTL_SECONDS" to "60")).first.linkTtlSeconds)
        assertEquals(900, load(mapOf("ASSET_LINK_TTL_SECONDS" to "900")).first.linkTtlSeconds)
    }

    @Test
    fun `the size limit must be 1 MiB to 2 GiB`() {
        for (bad in listOf("1048575", "2147483649", "big")) {
            val (config, problems) = load(mapOf("ASSET_MAX_BYTES" to bad))

            assertEquals(256L * 1024 * 1024, config.maxBytes, bad)
            assertEquals(1, problems.size, bad)
            assertTrue("ASSET_MAX_BYTES" in problems.single())
        }
        assertEquals(1_048_576L, load(mapOf("ASSET_MAX_BYTES" to "1048576")).first.maxBytes)
        assertEquals(2_147_483_648L, load(mapOf("ASSET_MAX_BYTES" to "2147483648")).first.maxBytes)
    }

    @Test
    fun `printing the config never shows a key`() {
        val storage = assertNotNull(load(full).first.storage)
        val text = AssetConfig(storage).toString()

        assertFalse("AKIDEXAMPLE" in text)
        assertFalse("super-secret-value" in text)
        assertTrue("<redacted>" in text)
    }
}
