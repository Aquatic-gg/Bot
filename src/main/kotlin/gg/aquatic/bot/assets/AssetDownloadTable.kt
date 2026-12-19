package gg.aquatic.bot.assets

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object AssetDownloadTable : Table("asset_downloads") {
    val id = uuid("id")
    val assetId = long("asset_id").references(AssetTable.id)
    val memberDiscordId = long("member_discord_id")
    val mintedAt = timestampWithTimeZone("minted_at").defaultExpression(CurrentTimestampWithTimeZone)
    val expiresAt = timestampWithTimeZone("expires_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("asset_downloads_member", false, memberDiscordId)
        index("asset_downloads_minted", false, mintedAt)
    }
}
