package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ReviewTable : Table("reviews") {
    val id = long("id").autoIncrement()
    val origin = varchar("origin", 16)
    val marketplace = varchar("marketplace", 16).nullable()
    val reviewRef = varchar("review_ref", 20).nullable()
    val listingRef = varchar("listing_ref", 20).nullable()
    val importHash = char("import_hash", 64).nullable()
    val productId = long("product_id").references(ProductTable.id).nullable()
    val rating = short("rating").nullable()
    val body = text("body").nullable()
    val authorName = varchar("author_name", 64).nullable()
    val reviewedAt = timestampWithTimeZone("reviewed_at").nullable()
    val sortAt = timestampWithTimeZone("sort_at")
    val sourceUrl = varchar("source_url", 512).nullable()
    val verifiedBuyer = bool("verified_buyer").default(false)
    val state = varchar("state", 16).default("VISIBLE")
    val moderatedAt = timestampWithTimeZone("moderated_at").nullable()
    val moderatedBy = long("moderated_by").references(SubjectTable.id).nullable()
    val moderationReason = varchar("moderation_reason", 500).nullable()
    val delistedAt = timestampWithTimeZone("delisted_at").nullable()
    val firstSeenAt = timestampWithTimeZone("first_seen_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("reviews_marketplace_ref", marketplace, reviewRef)
        uniqueIndex("reviews_import_hash", importHash)
        index("reviews_state_sort", false, state, sortAt, id)
        index("reviews_product_state_sort", false, productId, state, sortAt, id)
    }
}
