package gg.aquatic.bot.assets.download

import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.assets.storage.StoredCheck
import gg.aquatic.bot.assets.storage.UnconfiguredAssetStorage
import gg.aquatic.bot.assets.storage.UploadTarget
import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.net.URI
import java.time.Duration
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@Tag("integration")
class AssetDownloadServiceIT {
    private val fixture = AssetFixture()
    private val member = 424242L
    private val ttl = Duration.ofSeconds(120)

    private class FakeStorage : AssetStorage {
        val signed = mutableListOf<UUID>()

        override suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget? = null

        override suspend fun verify(key: String, size: Long, sha256: String): StoredCheck = StoredCheck.UNAVAILABLE

        override fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI {
            signed += downloadId
            return URI("https://files.test/$key?id=$downloadId&ttl=${ttl.seconds}")
        }

        override suspend fun delete(key: String): Boolean = true
    }

    private fun service(storage: AssetStorage = FakeStorage()) = AssetDownloadService(fixture.database, fixture.store, storage, ttl)

    private fun rows(): Long = runBlocking {
        fixture.database.transaction {
            exec("SELECT count(*) FROM asset_downloads") {
                it.next()
                it.getLong(1)
            } ?: 0L
        }
    }

    @Test
    fun `an open asset gives a licensed member a link with the configured lifetime and one row`() = runBlocking {
        val product = fixture.product()
        val asset = fixture.asset(product)
        fixture.license(member, product)
        val storage = FakeStorage()

        val before = java.time.Instant.now()
        val link = assertIs<DownloadResult.Link>(service(storage).mint(member, asset.id))

        assertEquals(storage.signed.single().toString(), link.uri.query.substringAfter("id=").substringBefore("&"))
        assertEquals(true, link.expiresAt >= before.plus(ttl) && link.expiresAt <= java.time.Instant.now().plus(ttl))
        assertEquals(1L, rows())
        assertEquals(1L, checkNotNull(fixture.store.get(asset.id)).downloadCount)
    }

    @Test
    fun `no license is refused and leaves no row`() = runBlocking {
        val product = fixture.product()
        val asset = fixture.asset(product)

        assertEquals(DownloadResult.Refused, service().mint(member, asset.id))
        assertEquals(DownloadResult.Refused, service().mint(member, asset.id + 1000))
        assertEquals(0L, rows())
    }

    @Test
    fun `a locked asset is refused until a grant exists`() = runBlocking {
        val product = fixture.product()
        val asset = fixture.asset(product, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        fixture.license(member, product)

        assertEquals(DownloadResult.Locked(Marketplace.BUILTBYBIT), service().mint(member, asset.id))
        assertEquals(0L, rows())

        fixture.grants.grantFromReview(member, product, Marketplace.BUILTBYBIT)

        assertIs<DownloadResult.Link>(service().mint(member, asset.id))
        assertEquals(1L, rows())
    }

    @Test
    fun `the eleventh link within ten minutes is rate limited and the count stays ten`() = runBlocking {
        val product = fixture.product()
        val asset = fixture.asset(product)
        fixture.license(member, product)
        val service = service()

        repeat(10) { assertIs<DownloadResult.Link>(service.mint(member, asset.id)) }

        assertEquals(DownloadResult.RateLimited, service.mint(member, asset.id))
        assertEquals(10L, rows())
        assertEquals(10L, checkNotNull(fixture.store.get(asset.id)).downloadCount)
    }

    @Test
    fun `no storage is unavailable and leaves no row and no count`() = runBlocking {
        val product = fixture.product()
        val asset = fixture.asset(product)
        fixture.license(member, product)

        assertEquals(DownloadResult.Unavailable, service(UnconfiguredAssetStorage).mint(member, asset.id))
        assertEquals(0L, rows())
        assertEquals(0L, checkNotNull(fixture.store.get(asset.id)).downloadCount)
    }
}
