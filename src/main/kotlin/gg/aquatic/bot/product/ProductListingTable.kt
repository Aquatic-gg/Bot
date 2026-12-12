package gg.aquatic.bot.product

import org.jetbrains.exposed.v1.core.Table

internal object ProductListingTable : Table("product_listings") {
    val productId = long("product_id").references(ProductTable.id)
    val marketplace = varchar("marketplace", 20)
    val url = varchar("url", 300)
    val priceMinor = integer("price_minor")
    val currency = char("currency", 3)

    override val primaryKey = PrimaryKey(productId, marketplace)
}
