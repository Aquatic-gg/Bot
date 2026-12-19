package gg.aquatic.bot.assets

/** The stored file of an asset; [sha256] is lowercase hex. */
data class AssetFile(
    val objectKey: String,
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
)
