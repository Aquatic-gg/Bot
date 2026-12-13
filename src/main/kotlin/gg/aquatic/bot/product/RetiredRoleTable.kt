package gg.aquatic.bot.product

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object RetiredRoleTable : Table("retired_product_roles") {
    val roleId = long("role_id")
    val retiredAt = timestampWithTimeZone("retired_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(roleId)
}
