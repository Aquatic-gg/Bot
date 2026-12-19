package gg.aquatic.bot.assets.grant

import gg.aquatic.bot.assets.AssetTable
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** The one-live-grant-per-scope unique index lives in the migration only: Exposed cannot express its COALESCE and partial predicate. */
internal object AssetGrantTable : Table("asset_unlock_grants") {
    val id = long("id").autoIncrement()
    val memberDiscordId = long("member_discord_id")
    val productId = long("product_id").references(ProductTable.id)
    val assetId = long("asset_id").references(AssetTable.id).nullable()
    val origin = varchar("source", 24)
    val marketplace = varchar("marketplace", 16).nullable()
    val grantedAt = timestampWithTimeZone("granted_at").defaultExpression(CurrentTimestampWithTimeZone)
    val grantedBy = long("granted_by").references(SubjectTable.id).nullable()
    val reason = varchar("reason", 500).nullable()
    val revokedAt = timestampWithTimeZone("revoked_at").nullable()
    val revokedBy = long("revoked_by").references(SubjectTable.id).nullable()
    val revokeReason = varchar("revoke_reason", 500).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("asset_unlock_grants_product", false, productId, assetId)
    }
}
