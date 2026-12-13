package gg.aquatic.bot.product

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.OffsetDateTime

/** Reads products with their listings; shared by the catalog and by the service, which returns what it wrote. */
internal object ProductQueries {
    fun load(tx: JdbcTransaction, where: Op<Boolean>? = null): List<Product> = tx.run {
        val rows = ProductTable.selectAll().let { query -> if (where == null) query else query.where(where) }
            .orderBy(ProductTable.slug)
            .toList()
        val listings = if (rows.isEmpty()) emptyMap() else {
            ProductListingTable.selectAll()
                .where { ProductListingTable.productId inList rows.map { it[ProductTable.id] } }
                .map { it[ProductListingTable.productId] to it.toListing() }
                .groupBy({ it.first }, { it.second })
        }
        rows.map { row ->
            row.toProduct(listings[row[ProductTable.id]].orEmpty().sortedBy { it.marketplace.ordinal })
        }
    }

    /** Role of every product, archived ones included; null for a product without a role. */
    fun roleIds(tx: JdbcTransaction): Map<Long, Long?> = tx.run {
        ProductTable.select(ProductTable.id, ProductTable.discordRoleId).associate { it[ProductTable.id] to it[ProductTable.discordRoleId] }
    }

    /** Roles products gave up that the bot still has to take from their holders. */
    fun retiredRoles(tx: JdbcTransaction): Set<Long> = tx.run {
        RetiredRoleTable.selectAll().mapTo(mutableSetOf()) { it[RetiredRoleTable.roleId] }
    }

    /** When [roleId] was retired, null when it is not; tells one retirement of a role from a later one. */
    fun retiredAt(tx: JdbcTransaction, roleId: Long): OffsetDateTime? = tx.run {
        RetiredRoleTable.select(RetiredRoleTable.retiredAt).where { RetiredRoleTable.roleId eq roleId }
            .singleOrNull()?.get(RetiredRoleTable.retiredAt)
    }

    /** Forgets [roleId] whichever retirement it is in; for a product taking the role again. */
    fun forgetRetired(tx: JdbcTransaction, roleId: Long) {
        tx.run { RetiredRoleTable.deleteWhere { RetiredRoleTable.roleId eq roleId } }
    }

    /** Forgets [roleId] only if it is still the retirement of [retiredAt], never one made after it. */
    fun forgetRetirement(tx: JdbcTransaction, roleId: Long, retiredAt: OffsetDateTime) {
        tx.run { RetiredRoleTable.deleteWhere { (RetiredRoleTable.roleId eq roleId) and (RetiredRoleTable.retiredAt eq retiredAt) } }
    }

    fun ResultRow.toListing() = Listing(
        marketplace = Marketplace.valueOf(this[ProductListingTable.marketplace]),
        url = this[ProductListingTable.url],
        priceMinor = this[ProductListingTable.priceMinor],
        currency = ListingCurrency.valueOf(this[ProductListingTable.currency]),
    )

    private fun ResultRow.toProduct(listings: List<Listing>) = Product(
        id = this[ProductTable.id],
        slug = this[ProductTable.slug],
        name = this[ProductTable.name],
        discordRoleId = this[ProductTable.discordRoleId],
        ticketCategoryId = this[ProductTable.ticketCategoryId],
        versionSource = this[ProductTable.versionSource],
        supportedVersions = this[ProductTable.supportedVersions],
        status = ProductStatus.valueOf(this[ProductTable.status]),
        createdAt = this[ProductTable.createdAt],
        updatedAt = this[ProductTable.updatedAt],
        listings = listings,
        bstatsPluginId = this[ProductTable.bstatsPluginId],
        githubRepo = this[ProductTable.githubRepo],
        pingRoleId = this[ProductTable.pingRoleId],
    )
}
