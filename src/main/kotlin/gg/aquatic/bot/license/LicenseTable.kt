package gg.aquatic.bot.license

import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object LicenseTable : Table("licenses") {
    val id = long("id").autoIncrement()
    val productId = long("product_id").references(ProductTable.id)
    val holderDiscordId = long("holder_discord_id").nullable()
    val origin =varchar("source", 20)
    val status = varchar("status", 16)
    val expiresAt = timestampWithTimeZone("expires_at").nullable()
    val staffSuspended = bool("staff_suspended").default(false)
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        index("licenses_holder", false, holderDiscordId)
        index("licenses_product", false, productId)
        index("licenses_expiry_order", false, expiresAt, id)
        index("licenses_expiry", false, expiresAt, filterCondition = { (status eq LicenseStatus.ACTIVE.name) and expiresAt.isNotNull() })
        index("licenses_live_newest", false, id, filterCondition = { (status eq LicenseStatus.ACTIVE.name) and (staffSuspended eq false) })
        index("licenses_suspended_newest", false, id, filterCondition = { (status eq LicenseStatus.ACTIVE.name) and (staffSuspended eq true) })
        index("licenses_dated_newest", false, id, filterCondition = { (status eq LicenseStatus.ACTIVE.name) and (staffSuspended eq false) and expiresAt.isNotNull() })
        index("licenses_closed_newest", false, id, filterCondition = { status neq LicenseStatus.ACTIVE.name })
    }
}
