package gg.aquatic.bot.showcase

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ShowcaseMessageTable : Table("showcase_messages") {
    val slot = varchar("slot", 48)
    val channelId = long("channel_id")
    val messageId = long("message_id").uniqueIndex()
    val contentHash = char("content_hash", 64)
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(slot)
}
