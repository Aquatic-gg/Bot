package gg.aquatic.bot.assets

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object AssetTable : Table("assets") {
    val id = long("id").autoIncrement()
    val productId = long("product_id").references(ProductTable.id)
    val title = varchar("title", 100)
    val description = varchar("description", 1000).default("")
    val version = varchar("version", 64).default("")
    val kind = varchar("kind", 16)
    val access = varchar("access", 16)
    val unlockMarketplace = varchar("unlock_marketplace", 16).nullable()
    val objectKey = varchar("object_key", 200).nullable()
    val fileName = varchar("file_name", 128).nullable()
    val sizeBytes = long("size_bytes").nullable()
    val sha256 = char("sha256", 64).nullable()
    val downloadCount = long("download_count").default(0)
    val archivedAt = timestampWithTimeZone("archived_at").nullable()
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        index("assets_product_archived", false, productId, archivedAt)
    }
}
