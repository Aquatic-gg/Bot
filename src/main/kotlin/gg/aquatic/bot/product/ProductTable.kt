package gg.aquatic.bot.product

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ProductTable : Table("products") {
    val id = long("id").autoIncrement()
    val slug = varchar("slug", 32).uniqueIndex()
    val name = varchar("name", 100)
    val discordRoleId = long("discord_role_id").nullable()
    val ticketCategoryId = long("ticket_category_id").nullable()
    val versionSource = varchar("version_source", 300).nullable()
    val supportedVersions = varchar("supported_versions", 100).nullable()
    val status = varchar("status", 16)
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(ROLE_INDEX, discordRoleId, filterCondition = { discordRoleId.isNotNull() })
    }

    const val ROLE_INDEX = "products_role_unique"
}
