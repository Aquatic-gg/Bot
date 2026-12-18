package gg.aquatic.bot.subuser

import gg.aquatic.bot.license.LicenseTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object SubuserGrantTable : Table("subuser_grants") {
    val id = long("id").autoIncrement()
    val licenseId = long("license_id").references(LicenseTable.id)
    val subuserDiscordId = long("subuser_discord_id").nullable()
    val status = varchar("status", 8)
    val invitedAt = timestampWithTimeZone("invited_at").defaultExpression(CurrentTimestampWithTimeZone)
    val acceptedAt = timestampWithTimeZone("accepted_at").nullable()
    val endedAt = timestampWithTimeZone("ended_at").nullable()
    val endKind = varchar("end_kind", 16).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("subuser_grants_open", licenseId, subuserDiscordId, filterCondition = { status neq SubuserStatus.ENDED.name })
        index("subuser_grants_subuser", false, subuserDiscordId)
        index("subuser_grants_open_newest", false, id, filterCondition = { status neq SubuserStatus.ENDED.name })
    }
}
