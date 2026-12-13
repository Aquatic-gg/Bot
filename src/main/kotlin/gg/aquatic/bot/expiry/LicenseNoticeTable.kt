package gg.aquatic.bot.expiry

import gg.aquatic.bot.license.LicenseTable
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object LicenseNoticeTable : Table("license_notices") {
    val licenseId = long("license_id").references(LicenseTable.id, onDelete = ReferenceOption.CASCADE)
    val kind = varchar("kind", 16)
    val expiresAt = timestampWithTimeZone("expires_at")
    val claimedAt = timestampWithTimeZone("claimed_at").defaultExpression(CurrentTimestampWithTimeZone)
    val delivered = bool("delivered")

    override val primaryKey = PrimaryKey(licenseId, kind, expiresAt)
}
