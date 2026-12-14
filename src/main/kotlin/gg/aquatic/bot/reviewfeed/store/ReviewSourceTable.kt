package gg.aquatic.bot.reviewfeed.store

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ReviewSourceTable : Table("review_feed_sources") {
    val marketplace = varchar("marketplace", 16)
    val listingRef = varchar("listing_ref", 20)
    val seededAt = timestampWithTimeZone("seeded_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(marketplace, listingRef)
}
