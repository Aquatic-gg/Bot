package gg.aquatic.bot.config

/** An S3-compatible bucket. The keys sign every request, so [toString] never prints them. */
data class AssetStorageConfig(
    val endpoint: String,
    val region: String,
    val bucket: String,
    val accessKey: String,
    val secretKey: String,
    val pathStyle: Boolean = true,
) {
    override fun toString(): String =
        "AssetStorageConfig(endpoint=$endpoint, region=$region, bucket=$bucket, pathStyle=$pathStyle, accessKey=<redacted>, secretKey=<redacted>)"
}
