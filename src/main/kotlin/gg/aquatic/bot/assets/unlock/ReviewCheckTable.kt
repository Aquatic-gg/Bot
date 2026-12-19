package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** One row per member, product and marketplace: the last check that asked the marketplace. It holds no buyer reference, resource id or review. */
internal object ReviewCheckTable : Table("asset_review_checks") {
    val id = long("id").autoIncrement()
    val memberDiscordId = long("member_discord_id")
    val productId = long("product_id").references(ProductTable.id)
    val marketplace = varchar("marketplace", 16)
    val outcome = varchar("outcome", 24)
    val checkedAt = timestampWithTimeZone("checked_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("asset_review_checks_key", true, memberDiscordId, productId, marketplace)
        index("asset_review_checks_product", false, productId)
    }
}
