package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object PunishmentTable : Table("punishments") {
    val id = long("id").autoIncrement()
    val userDiscordId = long("user_discord_id")
    val erasedSubject = long("erased_subject").references(SubjectTable.id).nullable()
    val type = varchar("type", 16)
    val productId = long("product_id").references(ProductTable.id).nullable()
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val expiresAt = timestampWithTimeZone("expires_at").nullable()
    val endedAt = timestampWithTimeZone("ended_at").nullable()
    val endKind = varchar("end_kind", 8).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("punishments_open_user", false, userDiscordId, filterCondition = { endedAt.isNull() })
        index("punishments_open_expiry", false, expiresAt, filterCondition = { endedAt.isNull() and expiresAt.isNotNull() })
        index("punishments_open_newest", false, id, filterCondition = { endedAt.isNull() })
    }
}
