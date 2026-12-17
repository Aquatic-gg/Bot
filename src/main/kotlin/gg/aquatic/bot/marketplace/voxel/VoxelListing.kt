package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductListingTable
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll

internal class VoxelListing(val product: Product, val ref: ListingRef) {
    companion object {
        // ProductService takes this same row lock before replacing, removing or archiving a listing.
        fun lockCurrent(tx: JdbcTransaction, purchase: MarketplacePurchase): Boolean = tx.run {
            val product = ProductTable.selectAll().where { ProductTable.id eq purchase.productId }.forUpdate().singleOrNull()
            if (product?.get(ProductTable.status) != ProductStatus.ACTIVE.name) return@run false
            val resource = purchase.payment.reference.substringBefore('-')
            if (purchase.payment.reference != "$resource-${purchase.buyerRef}") return@run false
            val listing = ProductListingTable.selectAll().where { ProductListingTable.marketplace eq Marketplace.POLYMART.name }
                .singleOrNull { ProductRules.voxelResource(it[ProductListingTable.url])?.toString() == resource }
            listing?.get(ProductListingTable.productId) == purchase.productId
        }

        fun active(products: List<Product>): List<VoxelListing> {
            val mapped = products.mapNotNull { product ->
                val listing = product.listings.singleOrNull { it.marketplace == Marketplace.POLYMART } ?: return@mapNotNull null
                val id = ProductRules.voxelResource(listing.url) ?: return@mapNotNull null
                VoxelListing(product, ListingRef(product.id, id.toString()))
            }
            val counts = mapped.groupingBy { it.ref.externalId }.eachCount()
            return mapped.filter { it.product.status == ProductStatus.ACTIVE && counts[it.ref.externalId] == 1 }
        }
    }
}
