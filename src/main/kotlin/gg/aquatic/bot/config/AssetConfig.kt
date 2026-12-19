package gg.aquatic.bot.config

/** Free assets. [storage] is null while no bucket is configured: catalog and grants work, uploads and downloads answer unavailable. */
data class AssetConfig(
    val storage: AssetStorageConfig? = null,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    val linkTtlSeconds: Int = DEFAULT_LINK_TTL_SECONDS,
) {
    companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024 * 1024
        const val DEFAULT_LINK_TTL_SECONDS = 300
    }
}
