package gg.aquatic.bot.assets

import java.time.Instant

/** One file transfer of an asset, from the target handed to staff until it is attached, replaced or abandoned. */
data class AssetUpload(
    val id: Long,
    val assetId: Long,
    val objectKey: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val contentType: String,
    val state: AssetUploadState,
    val expiresAt: Instant,
)
