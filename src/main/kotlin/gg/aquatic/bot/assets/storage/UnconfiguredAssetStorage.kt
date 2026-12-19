package gg.aquatic.bot.assets.storage

import java.net.URI
import java.time.Duration
import java.util.UUID

/** Used while no `ASSET_STORAGE_*` group is set: every operation answers unavailable. */
object UnconfiguredAssetStorage : AssetStorage {
    override suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget? = null

    override suspend fun verify(key: String, size: Long, sha256: String): StoredCheck = StoredCheck.UNAVAILABLE

    override fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI? = null

    override suspend fun delete(key: String): Boolean = false
}
