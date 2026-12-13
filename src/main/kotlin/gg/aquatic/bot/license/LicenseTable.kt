package gg.aquatic.bot.license

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object LicenseTable : Table("licenses") {
    val id = long("id").autoIncrement()
    val productId = long("product_id").references(ProductTable.id)
    val holderDiscordId = long("holder_discord_id")
    val origin =varchar("source", 20)
    val status = varchar("status", 16)
    val expiresAt = timestampWithTimeZone("expires_at").nullable()
    val staffSuspended = bool("staff_suspended").default(false)
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        index("licenses_holder", false, holderDiscordId)
        index("licenses_product", false, productId)
    }
}
