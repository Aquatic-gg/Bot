package gg.aquatic.bot.assets.storage

import java.net.URI
import java.time.Duration
import java.util.UUID

/** Where asset files live. Implementations never log a URL or signature. */
interface AssetStorage {
    /** A presigned PUT for exactly [size] bytes whose SHA-256 (lowercase hex) is [sha256]. */
    suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget?

    /** Reads the stored object and compares its size and SHA-256 itself; a mismatching object is deleted. */
    suspend fun verify(key: String, size: Long, sha256: String): StoredCheck

    /** A presigned GET that downloads as [fileName], bound to the [downloadId] row. */
    fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI?

    /** True when the object is gone afterwards, including when it never existed. */
    suspend fun delete(key: String): Boolean
}
