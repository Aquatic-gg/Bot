package gg.aquatic.bot.marketplace.store

import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object MarketplacePurchaseTable : Table("marketplace_purchases") {
    val id = long("id").autoIncrement()
    val marketplace = varchar("marketplace", 16)
    val paymentRef = varchar("payment_ref", 64)
    val buyerRef = varchar("buyer_ref", 64)
    val productId = long("product_id").references(ProductTable.id)
    val licenseId = long("license_id").references(LicenseTable.id)
    val state = varchar("state", 16)
    val lastExpiresAt = timestampWithTimeZone("last_expires_at").nullable()
    val misses = short("misses").default(0)
    val firstMissedAt = timestampWithTimeZone("first_missed_at").nullable()
    val lastSeenAt = timestampWithTimeZone("last_seen_at").nullable()
    val blacklistedAt = timestampWithTimeZone("blacklisted_at").nullable()
    val createdAt = timestampWithTimeZone("created_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("marketplace_purchases_license", licenseId)
        uniqueIndex("marketplace_purchases_payment", marketplace, paymentRef)
        index("marketplace_purchases_buyer", false, marketplace, buyerRef)
        index(
            "marketplace_purchases_tracked",
            false,
            marketplace,
            id,
            filterCondition = { (state eq PurchaseLinkStatus.ACTIVE.name) or ((state eq PurchaseLinkStatus.REFUNDED.name) and blacklistedAt.isNull()) },
        )
    }
}
