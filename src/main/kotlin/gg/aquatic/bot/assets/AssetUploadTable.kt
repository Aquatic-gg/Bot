package gg.aquatic.bot.assets

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object AssetUploadTable : Table("asset_uploads") {
    val id = long("id").autoIncrement()
    val assetId = long("asset_id").references(AssetTable.id)
    val objectKey = varchar("object_key", 200).uniqueIndex()
    val fileName = varchar("file_name", 128)
    val sizeBytes = long("size_bytes")
    val sha256 = char("sha256", 64)
    val contentType = varchar("content_type", 100)
    val state = varchar("state", 16)
    val expiresAt = timestampWithTimeZone("expires_at")
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val supersededAt = timestampWithTimeZone("superseded_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("asset_uploads_asset", false, assetId)
        index("asset_uploads_state_expires", false, state, expiresAt)
    }
}
