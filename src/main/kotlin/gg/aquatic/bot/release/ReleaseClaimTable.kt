package gg.aquatic.bot.release

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ReleaseClaimTable : Table("release_claims") {
    val productId = long("product_id").references(ProductTable.id)
    val tag = varchar("tag", 100)
    val deliveryId = varchar("delivery_id", 64).nullable()
    val title = varchar("title", 256)
    val body = varchar("body", 4000)
    val url = varchar("url", 300).nullable()
    val publishedAt = timestampWithTimeZone("published_at")
    val status = varchar("status", 16)
    val attempts = integer("attempts")
    val messageId = long("message_id").nullable()
    val claimedAt = timestampWithTimeZone("claimed_at")
    val postedAt = timestampWithTimeZone("posted_at").nullable()

    override val primaryKey = PrimaryKey(productId, tag)

    init {
        index("release_claims_pending", false, claimedAt, filterCondition = { status eq "PENDING" })
    }
}
