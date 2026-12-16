package gg.aquatic.bot.marketplace.poll

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object MarketplacePollStateTable : Table("marketplace_poll_state") {
    val marketplace = varchar("marketplace", 16)
    val cursorId = long("cursor_id").default(0L)
    val pausedUntil = timestampWithTimeZone("paused_until").nullable()
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(marketplace)
}
