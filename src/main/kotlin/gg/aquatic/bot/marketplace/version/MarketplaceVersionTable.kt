package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object MarketplaceVersionTable : Table("marketplace_versions") {
    val productId = long("product_id").references(ProductTable.id, onDelete = ReferenceOption.CASCADE)
    val marketplace = varchar("marketplace", 16)
    val resourceId = varchar("resource_id", 20)
    val version = varchar("version", 64).nullable()
    val releasedAt = timestampWithTimeZone("released_at").nullable()
    val checkedAt = timestampWithTimeZone("checked_at").nullable()
    val attemptedAt = timestampWithTimeZone("attempted_at")
    val failure = varchar("failure", 32).nullable()

    override val primaryKey = PrimaryKey(productId, marketplace)
}
