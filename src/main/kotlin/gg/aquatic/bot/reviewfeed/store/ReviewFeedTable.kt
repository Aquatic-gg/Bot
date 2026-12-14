package gg.aquatic.bot.reviewfeed.store

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ReviewFeedTable : Table("review_feed_entries") {
    val marketplace = varchar("marketplace", 16)
    val reviewRef = varchar("review_ref", 20)
    val listingRef = varchar("listing_ref", 20)
    val productId = long("product_id").references(ProductTable.id)
    val state = varchar("state", 16)
    val channelId = long("channel_id").nullable()
    val messageId = long("message_id").nullable()
    val contentHash = char("content_hash", 64).nullable()
    val misses = short("misses").default(0)
    val attempts = short("attempts").default(0)
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(marketplace, reviewRef)

    init {
        uniqueIndex("review_feed_entries_message", messageId)
        index("review_feed_entries_listing", false, marketplace, listingRef)
    }
}
