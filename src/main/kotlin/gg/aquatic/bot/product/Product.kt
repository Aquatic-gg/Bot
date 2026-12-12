package gg.aquatic.bot.product

import java.time.OffsetDateTime

/** The staff view of a product, with Discord ids and timestamps. Customers only ever see [ProductView]. */
data class Product(
    val id: Long,
    val slug: String,
    val name: String,
    val discordRoleId: Long?,
    val ticketCategoryId: Long?,
    val versionSource: String?,
    val supportedVersions: String?,
    val status: ProductStatus,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val listings: List<Listing>,
) {
    fun toView() = ProductView(slug, name, status, listings, versionSource, supportedVersions)
}
