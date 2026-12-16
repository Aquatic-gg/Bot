package gg.aquatic.bot.privacy

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ErasureRequestTable : Table("erasure_requests") {
    val id = long("id").autoIncrement()
    val userId = long("discord_user_id").uniqueIndex()
    val expiresAt = timestampWithTimeZone("expires_at")

    override val primaryKey = PrimaryKey(id)
}
