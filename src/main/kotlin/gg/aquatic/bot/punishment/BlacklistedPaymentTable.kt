package gg.aquatic.bot.punishment

import org.jetbrains.exposed.v1.core.Table

internal object BlacklistedPaymentTable : Table("blacklisted_payments") {
    val marketplace = varchar("marketplace", 16)
    val paymentRef = varchar("payment_ref", 64)
    val punishmentId = long("punishment_id").references(PunishmentTable.id)

    override val primaryKey = PrimaryKey(marketplace, paymentRef, punishmentId)
}
